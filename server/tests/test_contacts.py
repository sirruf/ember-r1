from test_api import call, paired
from test_owner import env, let_in, post, qrs  # noqa: F401 (fixtures)

from r1server.contacts import ContactsDrop, ContactsError

VCF = "BEGIN:VCARD\r\nVERSION:3.0\r\nFN:Маша\r\nTEL;TYPE=CELL:+1 555 123 4567\r\nEND:VCARD\r\nBEGIN:VCARD\r\nFN:Петя\r\nTEL:611\r\nEND:VCARD\r\n"


def plain(c, dev, method, path, payload=None):
    """A device call, its reply opened (test_api.call returns the decrypted response)."""
    return call(c, dev, method, path, payload)


def test_drop_waits_for_every_r1_then_goes(tmp_path):
    d = ContactsDrop(tmp_path)
    m = d.put(VCF, 100)
    assert m["cards"] == 2
    assert d.taken("a", m["id"], 101, {"a", "b"}) is False
    assert d.taken("b", "other", 102, {"a", "b"}) is False
    assert d.taken("b", m["id"], 103, {"a", "b"}) is True
    assert d.get() is None and d.view() is None


def test_drop_refuses_what_is_not_a_vcard(tmp_path):
    d = ContactsDrop(tmp_path)
    for bad, code in (("hello", "not_vcard"), ("BEGIN:VCARD\n" + "x" * 1_000_001, "too_large")):
        try:
            d.put(bad, 1)
            assert False
        except ContactsError as e:
            assert e.code == code


def test_the_page_drops_a_vcard_and_the_r1_takes_it_once(env, qrs):  # noqa: F811
    new, store, _ = env
    dev = paired(new(), store)
    c, _ = let_in(new, dev, qrs)
    assert post(c, "contacts").json() == {"drop": None}
    v = post(c, "contacts/put", {"vcf": VCF}).json()["drop"]
    assert v["cards"] == 2 and v["taken"] == [] and v["waiting"] == ["R1 test"]
    assert post(c, "contacts/put", {"vcf": "nope"}).json()["error"] == "not_vcard"
    r = plain(new(), dev, "GET", "/v1/contacts")
    got = r.json()
    assert got["vcf"] == VCF
    again = plain(new(), dev, "GET", "/v1/contacts?have=" + got["id"]).json()
    assert "vcf" not in again and again["id"] == got["id"]
    assert plain(new(), dev, "POST", "/v1/contacts/taken", {"id": got["id"]}).json() == {"ok": True, "deleted": True}
    assert post(c, "contacts").json() == {"drop": None}
    assert plain(new(), dev, "GET", "/v1/contacts").json() == {"id": None}


def test_contacts_need_a_signed_in_page(env):  # noqa: F811
    new, _, _ = env
    assert post(new(), "contacts/put", {"vcf": VCF}).status_code == 401
