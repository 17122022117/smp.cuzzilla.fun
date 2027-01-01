"""Plugs in a controller (uinput), presses A once, pulls it out again. Runs in the container (screen.py)."""
import fcntl
import os
import struct
import time

f = os.open("/dev/uinput", os.O_WRONLY | os.O_NONBLOCK)
fcntl.ioctl(f, 0x40045564, 1)                                          # UI_SET_EVBIT: keys, axes
fcntl.ioctl(f, 0x40045564, 3)
for button in (0x130, 0x131, 0x133, 0x134, 0x136, 0x137, 0x13A, 0x13B, 0x13C, 0x13D, 0x13E):
    fcntl.ioctl(f, 0x40045565, button)
for axis in (0, 1, 2, 3, 4, 5, 16, 17):
    fcntl.ioctl(f, 0x40045567, axis)
    low, high = (0, 255) if axis in (2, 5) else (-1, 1) if axis > 5 else (-32768, 32767)
    fcntl.ioctl(f, 0x401C5504, struct.pack("<HxxIiiiii", axis, 0, low, high, 0, 0, 0)[:28])
fcntl.ioctl(f, 0x405C5503, struct.pack("<HHHH80sI", 3, 0x45E, 0x28E, 0x110, b"Microsoft X-Box 360 pad", 0))
fcntl.ioctl(f, 0x5501)                                                 # UI_DEV_CREATE
time.sleep(2)
for down in (1, 0):
    os.write(f, struct.pack("<qqHHi", 0, 0, 1, 0x130, down) + struct.pack("<qqHHi", 0, 0, 0, 0, 0))
    time.sleep(0.3)
