#!/usr/bin/env python3
"""Collect every image the inactive slot needs into one folder for the OTA generator.

The first EMBER OTA has to be a full one: slot B still carries Rabbit's 2025
firmware (lk, tee, preloader...), and the MediaTek boot HAL switches the eMMC
boot partition (boot0 <-> boot1) together with the slot, so slot B also boots
its own preloader. Everything below is written to the *_b partitions.

    ota_stage.py <out_dir> [--dump DIR] [--images DIR]

Writes <out_dir>/<partition>.img, dynamic_partitions_info.txt and stage.json
(sha256 and size of every image).
"""
import argparse
import hashlib
import json
import os
import shutil
import struct
import subprocess
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
DUMP = os.environ.get('DUMP')  # your own rabbit_OS partition dump
IMAGES = os.path.join(HERE, 'work', 'out')

# partition in the payload -> file in the dump (slot A, the 2026 firmware that boots now)
FIRMWARE = {
    'preloader': '_emmc_boot1.bin',   # whole eMMC boot0 -> preloader_b = mmcblk0boot1
    'lk': 'lk_a.bin',
    'tee': 'tee_a.bin',
    'gz': 'gz_a.bin',
    'scp': 'scp_a.bin',
    'sspm': 'sspm_a.bin',
    'spmfw': 'spmfw_a.bin',
    'md1img': 'md1img_a.bin',
    'dtbo': 'dtbo_a.bin',
    'boot': 'boot_a.bin',
    'vbmeta_system': 'vbmeta_system_a.bin',
    'vbmeta_vendor': 'vbmeta_vendor_a.bin',
}
# init_boot and vendor_boot are identical in both slots; init_boot_b is also
# labelled block_device, which update_engine may not write.
SAME_IN_BOTH = ('init_boot', 'vendor_boot')

DYNAMIC = ('system', 'product', 'vendor')
GROUP = 'main'
GROUP_SIZE = 8789966848  # main_a in the super metadata of the dump

AVB_FLAGS_OFFSET = 120
AVB_FLAGS_DISABLED = 3  # HASHTREE_DISABLED | VERIFICATION_DISABLED, as fastboot --disable-verity --disable-verification


def sha256(path):
    h = hashlib.sha256()
    with open(path, 'rb') as f:
        for chunk in iter(lambda: f.read(8 << 20), b''):
            h.update(chunk)
    return h.hexdigest()


def copy(src, dst):
    if not os.path.isfile(src):
        sys.exit(f'missing file: {src}')
    shutil.copyfile(src, dst)


def check_sums(images):
    """work/out/SHA256SUMS must match: never stage a half-built image."""
    sums = os.path.join(images, 'SHA256SUMS')
    if not os.path.isfile(sums):
        sys.exit(f'missing {sums}: run build_system.sh first')
    for line in open(sums):
        digest, name = line.split()
        if sha256(os.path.join(images, name.lstrip('*'))) != digest:
            sys.exit(f'{name}: does not match SHA256SUMS')


def vbmeta_disabled(src, dst):
    data = bytearray(open(src, 'rb').read())
    if data[:4] != b'AVB0':
        sys.exit(f'{src}: not a vbmeta image')
    struct.pack_into('>I', data, AVB_FLAGS_OFFSET, AVB_FLAGS_DISABLED)
    open(dst, 'wb').write(data)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('out')
    ap.add_argument('--dump', default=DUMP, required=DUMP is None)
    ap.add_argument('--images', default=IMAGES)
    a = ap.parse_args()

    check_sums(a.images)
    os.makedirs(a.out, exist_ok=True)
    for part, name in FIRMWARE.items():
        copy(os.path.join(a.dump, name), os.path.join(a.out, f'{part}.img'))
    vbmeta_disabled(os.path.join(a.dump, 'vbmeta_a.bin'), os.path.join(a.out, 'vbmeta.img'))
    copy(os.path.join(a.images, 'system_a.img'), os.path.join(a.out, 'system.img'))
    copy(os.path.join(a.images, 'product_a.img'), os.path.join(a.out, 'product.img'))
    vendor = os.path.join(a.out, 'vendor.img')
    subprocess.run([sys.executable, '-I', os.path.join(HERE, 'tools', 'lp_extract.py'),
                    os.path.join(a.dump, 'super.bin'), 'vendor_a', vendor], check=True)

    with open(os.path.join(a.out, 'dynamic_partitions_info.txt'), 'w') as f:
        f.write('use_dynamic_partitions=true\n'
                f'super_partition_groups={GROUP}\n'
                f'super_{GROUP}_group_size={GROUP_SIZE}\n'
                f'super_{GROUP}_partition_list={" ".join(DYNAMIC)}\n'
                'virtual_ab=true\n'
                'virtual_ab_compression=true\n'
                'virtual_ab_compression_method=gz\n')

    parts = list(FIRMWARE) + ['vbmeta'] + list(DYNAMIC)
    stage = {'version': open(os.path.join(a.images, 'VERSION')).read().strip(), 'partitions': {}}
    for p in parts:
        path = os.path.join(a.out, f'{p}.img')
        size = os.path.getsize(path)
        if size % 4096:
            sys.exit(f'{p}.img: size {size} is not a multiple of 4096')
        stage['partitions'][p] = {'size': size, 'sha256': sha256(path)}
    json.dump(stage, open(os.path.join(a.out, 'stage.json'), 'w'), indent=1)
    total = sum(v['size'] for v in stage['partitions'].values())
    print(f'EMBER {stage["version"]}: {len(parts)} partitions, {total / 2**20:.0f} MB -> {a.out}')


if __name__ == '__main__':
    main()
