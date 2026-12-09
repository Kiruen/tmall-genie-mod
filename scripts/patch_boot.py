import gzip
import io
import os
import struct

BACKUP_BOOT = r"C:\Projects\Capable\tmall-genie-mod\backups\boot.img"
PATCHED_BOOT = r"C:\Projects\Capable\tmall-genie-mod\backups\boot_adb.img"


def align(n: int, p: int) -> int:
    return ((n + p - 1) // p) * p


def parse_cpio(cpio_bytes: bytes):
    entries = []
    pos = 0
    while pos < len(cpio_bytes):
        if cpio_bytes[pos : pos + 6] != b"070701":
            raise ValueError(f"Invalid cpio magic at {pos}: {cpio_bytes[pos:pos+6]!r}")
        hdr = cpio_bytes[pos : pos + 110]
        namesize = int(hdr[94:102], 16)
        filesize = int(hdr[54:62], 16)
        name_bytes = cpio_bytes[pos + 110 : pos + 110 + namesize]
        data_pos = align(pos + 110 + namesize, 4)
        content = cpio_bytes[data_pos : data_pos + filesize]
        entries.append((hdr, name_bytes, content))
        name = name_bytes[:-1].decode("utf-8", "ignore")
        if name == "TRAILER!!!":
            break
        pos = align(data_pos + filesize, 4)
    return entries


def build_cpio(entries) -> bytes:
    out = io.BytesIO()
    for hdr, name_bytes, content in entries:
        filesize_hex = f"{len(content):08X}".encode("ascii")
        new_hdr = hdr[:54] + filesize_hex + hdr[62:]
        out.write(new_hdr)
        out.write(name_bytes)
        pad1 = align(110 + len(name_bytes), 4) - (110 + len(name_bytes))
        if pad1:
            out.write(b"\x00" * pad1)
        out.write(content)
        pad2 = align(len(content), 4) - len(content)
        if pad2:
            out.write(b"\x00" * pad2)
    return out.getvalue()


def main():
    with open(BACKUP_BOOT, "rb") as f:
        data = f.read()

    assert data[:8] == b"ANDROID!", "Not an Android boot image"
    ksize, kaddr, rsize, raddr, ssize, saddr, taddr, psize, hdr_ver, os_ver = struct.unpack(
        "<10I", data[8:48]
    )

    k_off = psize
    r_off = k_off + align(ksize, psize)
    s_off = r_off + align(rsize, psize)

    header = bytearray(data[:psize])
    kernel = data[k_off : k_off + ksize]
    ramdisk_gz = data[r_off : r_off + rsize]
    second = data[s_off : s_off + ssize] if ssize > 0 else b""

    cpio = gzip.decompress(ramdisk_gz)
    entries = parse_cpio(cpio)

    patched = False
    new_entries = []
    inject_block = (
        "\non boot\n"
        "    setprop persist.sys.adb.enabled 1\n"
        "    setprop persist.adb.tcp.port 5555\n"
        "    setprop service.adb.tcp.port 5555\n"
    ).encode("utf-8")

    for hdr, name_bytes, content in entries:
        name = name_bytes[:-1].decode("utf-8", "ignore")
        if name == "init.usb.rc":
            if b"persist.sys.adb.enabled" not in content:
                content = content + inject_block
            patched = True
        new_entries.append((hdr, name_bytes, content))

    assert patched, "init.usb.rc not found in ramdisk"

    new_cpio = build_cpio(new_entries)
    buf = io.BytesIO()
    with gzip.GzipFile(fileobj=buf, mode="wb", mtime=0) as gz:
        gz.write(new_cpio)
    new_ramdisk_gz = buf.getvalue()

    # Update ramdisk_size in header (offset 16, uint32 LE)
    struct.pack_into("<I", header, 16, len(new_ramdisk_gz))

    out = bytearray()
    out += header
    out += kernel + b"\x00" * (align(len(kernel), psize) - len(kernel))
    out += new_ramdisk_gz + b"\x00" * (align(len(new_ramdisk_gz), psize) - len(new_ramdisk_gz))
    if ssize > 0:
        out += second + b"\x00" * (align(len(second), psize) - len(second))

    assert len(out) <= len(data), f"Patched boot ({len(out)}) exceeds partition size ({len(data)})"

    with open(PATCHED_BOOT, "wb") as f:
        f.write(out)

    print(f"Created {PATCHED_BOOT}: {len(out)} bytes (orig ramdisk={rsize}, new ramdisk={len(new_ramdisk_gz)})")


if __name__ == "__main__":
    main()
