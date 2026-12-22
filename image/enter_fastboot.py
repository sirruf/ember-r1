#!/usr/bin/env python3
"""Put a powered-off Rabbit R1 into fastboot — what the Rabbit Flash Tool does, without the 1.5 s race.

Run it, then plug the powered-off R1 in. The MediaTek preloader (USB 0e8d:2000) shows up on macOS as a
/dev/cu.usbmodem* serial port for ~1.5 s; we open the first new one and send "FASTBOOT" (same bytes as the
Flash Tool's enterFastbootFromBrom). Nothing is written to the device's storage.

    python3 image/enter_fastboot.py        (Ctrl-C to stop)
"""
import glob
import os
import sys
import termios
import time


def ports():
    return set(glob.glob("/dev/cu.usbmodem*"))


def main():
    before = ports()
    print("Waiting for the R1: power it off and plug in the cable…", flush=True)
    while True:
        new = ports() - before
        for p in sorted(new):
            try:
                fd = os.open(p, os.O_RDWR | os.O_NOCTTY | os.O_NONBLOCK)
                try:
                    attrs = termios.tcgetattr(fd)
                    attrs[4] = attrs[5] = termios.B115200
                    attrs[3] = 0  # raw
                    termios.tcsetattr(fd, termios.TCSANOW, attrs)
                except termios.error:
                    pass
                os.write(fd, b"FASTBOOT")
                time.sleep(0.05)
                os.close(fd)
                print(f"Sent FASTBOOT to {p}. The R1 should show FASTBOOT; check with: fastboot devices")
                return 0
            except OSError as e:
                print(f"{p}: {e.strerror}, trying again", flush=True)
        before &= ports()  # a port that vanished and comes back counts as new
        time.sleep(0.01)


if __name__ == "__main__":
    try:
        sys.exit(main())
    except KeyboardInterrupt:
        sys.exit(130)
