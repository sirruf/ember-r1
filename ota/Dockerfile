# EMBER OTA payload generator: AOSP delta_generator from the Android 13 branch
# (the update_engine on the R1 is Android 13 too), in a throwaway Linux container.
# Runs the same on the server (x86_64) and on the Mac (Apple silicon, under Rosetta).
FROM --platform=linux/amd64 debian:bookworm-slim

RUN apt-get update \
 && apt-get install -y --no-install-recommends ca-certificates curl unzip python3 python3-protobuf python3-six openssl \
 && rm -rf /var/lib/apt/lists/*

# Official AOSP CI build aosp-android13-gsi #17257712 (aosp_cf_x86_64_phone-userdebug), pinned by sha256.
ARG OTATOOLS_URL=https://ci.android.com/builds/submitted/17257712/aosp_cf_x86_64_phone-userdebug/latest/raw/otatools.zip
ARG OTATOOLS_SHA256=e675e14011a63daba6d093d6baf6d655b50ee5c09eada6ed1712e1bacd9d4982
RUN curl -fsSL -o /tmp/otatools.zip "$OTATOOLS_URL" \
 && echo "$OTATOOLS_SHA256  /tmp/otatools.zip" | sha256sum -c - \
 && mkdir -p /opt/otatools \
 && unzip -q /tmp/otatools.zip 'bin/*' 'lib64/*' -d /opt/otatools \
 && rm /tmp/otatools.zip

ENV PATH=/opt/otatools/bin:$PATH \
    LD_LIBRARY_PATH=/opt/otatools/lib64 \
    PROTOCOL_BUFFERS_PYTHON_IMPLEMENTATION=python \
    PYTHONPATH=/opt/aosp
# every library delta_generator needs is in the image
RUN ! ldd /opt/otatools/bin/delta_generator | grep "not found"

COPY aosp /opt/aosp
COPY otagen.sh /usr/local/bin/otagen
RUN chmod 755 /usr/local/bin/otagen && useradd -m -u 1000 ota
USER ota
WORKDIR /work
ENTRYPOINT ["otagen"]
