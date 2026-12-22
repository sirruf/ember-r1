import httpx
from fastapi.testclient import TestClient

from r1server.main import create_app
from r1server.podcast import Podcasts, parse_feed, public_url, seconds
from r1server.speech import FakeAsr
from r1server.store import Store
from test_api import NOW, call, paired

FEED = b"""<?xml version="1.0"?>
<rss xmlns:itunes="http://www.itunes.com/dtds/podcast-1.0.dtd" version="2.0"><channel>
<title>Test Show</title><itunes:author>Host</itunes:author>
<item><title>Old</title><guid>g1</guid><pubDate>Mon, 01 Dec 2025 10:00:00 +0000</pubDate>
 <enclosure url="https://cdn.example.org/1.mp3" type="audio/mpeg"/><itunes:duration>59:30</itunes:duration></item>
<item><title>New</title><guid>g2</guid><pubDate>Mon, 08 Dec 2025 10:00:00 +0000</pubDate>
 <enclosure url="https://cdn.example.org/2.mp3" type="audio/mpeg"/><itunes:duration>3600</itunes:duration>
 <description>&lt;p&gt;Hello &lt;b&gt;there&lt;/b&gt;&lt;/p&gt;</description></item>
<item><title>No audio</title></item>
</channel></rss>"""


def test_parse_feed_newest_first():
    f = parse_feed(FEED)
    assert f["title"] == "Test Show" and f["author"] == "Host"
    assert [e["id"] for e in f["episodes"]] == ["g2", "g1"]
    assert f["episodes"][0]["duration"] == 3600 and f["episodes"][1]["duration"] == 3570
    assert f["episodes"][0]["summary"] == "Hello there"
    assert seconds("1:02:03") == 3723 and seconds("") == 0


def test_private_addresses_refused():
    assert not public_url("http://127.0.0.1/feed")
    assert not public_url("http://192.168.1.10/feed")
    assert not public_url("file:///etc/passwd")


def _app(tmp_path, handler):
    p = Podcasts(transport=httpx.MockTransport(handler),
                 resolve=lambda h, port, proto=0: [(2, 1, 6, "", ("10.0.0.9" if "evil" in h else "93.184.215.14", port))])
    store = Store(tmp_path / "r1.sqlite")
    client = TestClient(create_app(store=store, data_dir=str(tmp_path), clock=lambda: NOW, asr=FakeAsr(), podcasts=p))
    return client, paired(client, store)


def test_search_and_feed(tmp_path):
    def handler(req: httpx.Request):
        if req.url.host == "itunes.apple.com":
            assert req.url.params["media"] == "podcast"
            return httpx.Response(200, json={"results": [
                {"collectionName": "Test Show", "artistName": "Host", "feedUrl": "https://feeds.example.org/rss", "trackCount": 2},
                {"collectionName": "No feed"}]})
        if req.url.path == "/moved":
            return httpx.Response(302, headers={"location": "https://feeds.example.org/rss"})
        if req.url.path == "/evil":
            return httpx.Response(302, headers={"location": "https://evil.local/rss"})
        return httpx.Response(200, content=FEED)

    client, dev = _app(tmp_path, handler)
    r = call(client, dev, "POST", "/v1/podcast/search", {"q": "test"})
    assert r.status_code == 200 and [s["title"] for s in r.json()["shows"]] == ["Test Show"]
    r = call(client, dev, "POST", "/v1/podcast/feed", {"url": "https://feeds.example.org/moved"})
    assert r.status_code == 200 and r.json()["episodes"][0]["title"] == "New"
    assert call(client, dev, "POST", "/v1/podcast/feed", {"url": "https://feeds.example.org/evil"}).status_code == 422
    assert call(client, dev, "POST", "/v1/podcast/feed", {"url": "ftp://x"}).status_code == 400
