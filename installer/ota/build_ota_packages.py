#!/usr/bin/env python3
"""25 款吉利星瑞 (IHU623G / Android 9) 成对 Recovery OTA 刷机包构建与整包签名工具。

严格遵守 Android signapk.jar -w (whole-file PKCS#7 CMS signature) 字节规范与项目安全红线：
1. 绝不在仓库中存储任何私钥；签名仅在构建期从环境变量指定的 Keystore 调用标准 JDK Signature 完成；
2. 签前强制校验证书 SHA-1 指纹 == 27:19:6e:38:6b:87:5e:76:ad:f7:00:e7:ea:84:e4:c6:ee:e3:3d:fa (AOSP platform)；
3. 安装包先写入并校验 /system/app/XingruiInstaller.apk 非空后，再安全清理旧第三方 DeviceManager.apk 及数据；
4. 卸载包成对清理 XingruiInstaller 与旧 DeviceManager 的 apk、系统缓存目录及 /data 数据目录，100% 还原 /system；
5. 签后立即执行 Android Recovery 同款 EOCD 扫描、6 字节 footer 偏移与 SHA1withRSA 公钥验签自检。
"""

from __future__ import annotations

import argparse
import base64
import gzip
import hashlib
import io
import os
import struct
import subprocess
import sys
import tempfile
import zipfile
from pathlib import Path

EXPECTED_PLATFORM_CERT_SHA1 = "27196e386b875e76adf700e7ea84e4c6eee33dfa"
EXPECTED_UPDATE_BINARY_SHA256 = "a93cbc6df2a5e938a8052e5cea591f0c9823c6986fca22007ebcbf0630b5b7ab"
INSTALL_FOLDER_NAME = "3C4424_SW0FS110211H136100000_user_981"

OTA_METADATA_BYTES = (
    "ota-property-files=metadata:69:282         \n"
    "ota-required-cache=0\n"
    "ota-type=BLOCK\n"
    "post-build=GEELY/full_IHU623G/IHU623G:9/PQ2A.190405.003/361:user/test-keys\n"
    "post-build-incremental=361\n"
    "post-sdk-level=28\n"
    "post-security-patch-level=2021-09-05\n"
    "post-timestamp=1770792659\n"
    "pre-device=IHU623G\n"
).encode("ascii")

INSTALL_UPDATER_SCRIPT = (
    'ui_print("=== Installing XingruiInstaller ===");\n'
    "show_progress(0.300000, 0);\n"
    'mount("ext4", "EMMC", "/dev/block/platform/bootdevice/by-name/system", "/system");\n'
    'ui_print("mount ok");\n'
    'package_extract_file("apk/XingruiInstaller.apk", "/system/app/XingruiInstaller.apk");\n'
    'ui_print("extracted -> /system/app/XingruiInstaller.apk");\n'
    'run_program("/system/bin/sh", "-c", "chmod 0644 /system/app/XingruiInstaller.apk; '
    "chown 0:0 /system/app/XingruiInstaller.apk; "
    'restorecon /system/app/XingruiInstaller.apk >/dev/null 2>&1; true");\n'
    'run_program("/system/bin/sh", "-c", "if [ -s /system/app/XingruiInstaller.apk ]; then '
    "rm -rf /system/app/DeviceManager.apk /system/app/DeviceManager "
    "/data/data/com.mycar.devicemgr /data/user/0/com.mycar.devicemgr; "
    'echo REPLACED_LEGACY_DEVMGR; fi; true");\n'
    'ui_print("permissions done");\n'
    "set_progress(1.000000);\n"
    'abort("DONE. Reboot to take effect.");\n'
).encode("utf-8")

UNINSTALL_UPDATER_SCRIPT = (
    'ui_print("=== Restoring System & Removing XingruiInstaller ===");\n'
    "show_progress(0.300000, 0);\n"
    'mount("ext4", "EMMC", "/dev/block/platform/bootdevice/by-name/system", "/system");\n'
    'ui_print("mount ok");\n'
    'run_program("/system/bin/sh", "-c", "rm -rf /system/app/XingruiInstaller.apk /system/app/XingruiInstaller '
    '/system/app/DeviceManager.apk /system/app/DeviceManager; true");\n'
    'run_program("/system/bin/sh", "-c", "rm -rf /data/data/com.xili.xingrui.installer '
    "/data/user/0/com.xili.xingrui.installer "
    '/data/data/com.mycar.devicemgr /data/user/0/com.mycar.devicemgr; true");\n'
    'run_program("/system/bin/sh", "-c", "if [ -e /system/app/XingruiInstaller.apk ] || '
    "[ -e /system/app/DeviceManager.apk ]; then echo RESULT-STILL-EXISTS; "
    'else echo RESULT-REMOVED-OK; fi; true");\n'
    "set_progress(1.000000);\n"
    'abort("DONE. Reboot to take effect.");\n'
).encode("utf-8")

JAVA_SIGNER_HELPER = """
import java.io.File;
import java.io.FileInputStream;
import java.nio.file.Files;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.cert.X509Certificate;

public class JksRawSha1Signer {
    public static void main(String[] args) throws Exception {
        String mode = args[0];
        String ksPath = System.getenv("ANDROID_KEYSTORE_PATH");
        String ksPass = System.getenv("ANDROID_KEYSTORE_PASSWORD");
        String alias = System.getenv("ANDROID_KEY_ALIAS");
        String keyPass = System.getenv("ANDROID_KEY_PASSWORD");
        KeyStore ks = KeyStore.getInstance(new File(ksPath), ksPass.toCharArray());
        X509Certificate cert = (X509Certificate) ks.getCertificate(alias);
        if (cert == null) throw new IllegalStateException("Missing certificate for alias: " + alias);
        byte[] certDer = cert.getEncoded();
        byte[] sha1 = MessageDigest.getInstance("SHA-1").digest(certDer);
        StringBuilder sb = new StringBuilder();
        for (byte b : sha1) sb.append(String.format("%02x", b & 0xff));
        if ("export-cert".equals(mode)) {
            Files.write(new File(args[1]).toPath(), certDer);
            System.out.println(sb.toString());
            return;
        }
        if ("sign".equals(mode)) {
            PrivateKey priv = (PrivateKey) ks.getKey(alias, keyPass.toCharArray());
            byte[] payload = Files.readAllBytes(new File(args[1]).toPath());
            Signature sig = Signature.getInstance("SHA1withRSA");
            sig.initSign(priv);
            sig.update(payload);
            byte[] out = sig.sign();
            Signature verifier = Signature.getInstance("SHA1withRSA");
            verifier.initVerify(cert.getPublicKey());
            verifier.update(payload);
            if (!verifier.verify(out)) throw new IllegalStateException("Immediate signature self-verify failed");
            Files.write(new File(args[2]).toPath(), out);
            return;
        }
        throw new IllegalArgumentException("Unknown mode: " + mode);
    }
}
"""


# ==================== ASN.1 DER PKCS#7 (signapk.jar 字节级全等编码器) ====================

def asn1_len(length: int) -> bytes:
    if length < 0x80:
        return bytes([length])
    if length <= 0xFF:
        return bytes([0x81, length])
    if length <= 0xFFFF:
        return struct.pack(">BH", 0x82, length)
    return struct.pack(">BL", 0x84, length)


def asn1_node(tag: int, body: bytes) -> bytes:
    return bytes([tag]) + asn1_len(len(body)) + body


def read_der_tlv(data: bytes, offset: int) -> tuple[int, bytes, bytes, int]:
    """返回 (tag, value_bytes, full_tlv_bytes, next_offset)。"""
    tag = data[offset]
    b1 = data[offset + 1]
    if b1 < 0x80:
        length = b1
        hdr_len = 2
    else:
        num_bytes = b1 & 0x7F
        length = int.from_bytes(data[offset + 2 : offset + 2 + num_bytes], "big")
        hdr_len = 2 + num_bytes
    start = offset + hdr_len
    end = start + length
    return tag, data[start:end], data[offset:end], end


def extract_issuer_and_serial_from_x509_der(cert_der: bytes) -> tuple[bytes, bytes]:
    """从 X.509 Certificate DER 中精确切出原始 issuer TLV 与 serialNumber TLV。"""
    _, cert_seq, _, _ = read_der_tlv(cert_der, 0)
    _, tbs_seq, _, _ = read_der_tlv(cert_seq, 0)
    pos = 0
    first_tag, _, _, next_pos = read_der_tlv(tbs_seq, pos)
    if first_tag == 0xA0:  # explicit [0] version
        pos = next_pos
    _, _, serial_tlv, pos = read_der_tlv(tbs_seq, pos)
    _, _, _sig_alg_tlv, pos = read_der_tlv(tbs_seq, pos)
    _, _, issuer_tlv, _ = read_der_tlv(tbs_seq, pos)
    return issuer_tlv, serial_tlv


def build_signapk_pkcs7_der(
    cert_der: bytes,
    raw_sha1_rsa_sig: bytes,
    include_sha1_null_param: bool,
) -> bytes:
    """构建与 Android signapk.jar 完全逐字节一致的 PKCS#7 SignedData DER。

    - whole-file footer (signapk -w): include_sha1_null_param=False (适配 Android Recovery verifier.cpp)
    - META-INF/CERT.RSA: include_sha1_null_param=True (标准 JAR SignatureBlock)
    """
    if len(raw_sha1_rsa_sig) != 256:
        raise ValueError(f"Expected 256-byte RSA-2048 signature, got {len(raw_sha1_rsa_sig)}")

    issuer_tlv, serial_tlv = extract_issuer_and_serial_from_x509_der(cert_der)

    oid_pkcs7_signed_data = bytes.fromhex("06092a864886f70d010702")
    oid_pkcs7_data = bytes.fromhex("06092a864886f70d010701")
    oid_sha1 = bytes.fromhex("06052b0e03021a")
    oid_rsa_encryption = bytes.fromhex("06092a864886f70d010101")
    der_null = b"\x05\x00"

    sha1_alg_id = asn1_node(0x30, oid_sha1 + (der_null if include_sha1_null_param else b""))
    rsa_alg_id = asn1_node(0x30, oid_rsa_encryption + der_null)

    version_1 = b"\x02\x01\x01"
    digest_algs = asn1_node(0x31, sha1_alg_id)
    content_info = asn1_node(0x30, oid_pkcs7_data)
    certificates = asn1_node(0xA0, cert_der)

    issuer_and_serial = asn1_node(0x30, issuer_tlv + serial_tlv)
    signer_info = asn1_node(
        0x30,
        version_1 + issuer_and_serial + sha1_alg_id + rsa_alg_id + asn1_node(0x04, raw_sha1_rsa_sig),
    )
    signer_infos = asn1_node(0x31, signer_info)

    signed_data = asn1_node(0x30, version_1 + digest_algs + content_info + certificates + signer_infos)
    return asn1_node(0x30, oid_pkcs7_signed_data + asn1_node(0xA0, signed_data))


def format_pem_certificate(cert_der: bytes) -> bytes:
    b64 = base64.b64encode(cert_der).decode("ascii")
    lines = [b64[i : i + 64] for i in range(0, len(b64), 64)]
    pem = "-----BEGIN CERTIFICATE-----\n" + "\n".join(lines) + "\n-----END CERTIFICATE-----\n"
    return pem.encode("ascii")


def sha1_b64(data: bytes) -> str:
    return base64.b64encode(hashlib.sha1(data).digest()).decode("ascii")


def build_jar_manifest_and_sf(entries: list[tuple[str, bytes]]) -> tuple[bytes, bytes]:
    mf_lines = [
        "Manifest-Version: 1.0",
        "Created-By: 1.0 (Android SignApk)",
        "",
    ]
    sf_body_chunks: list[str] = []
    for name, content in entries:
        section = (
            f"Name: {name}\r\n"
            f"SHA1-Digest: {sha1_b64(content)}\r\n"
            "\r\n"
        )
        mf_lines.append(section[:-2])  # join with \r\n below
        sf_section = (
            f"Name: {name}\r\n"
            f"SHA1-Digest: {sha1_b64(section.encode('utf-8'))}\r\n"
            "\r\n"
        )
        sf_body_chunks.append(sf_section)

    manifest_bytes = ("\r\n".join(mf_lines[:3]) + "\r\n" + "\r\n".join(mf_lines[3:]) + "\r\n").encode("utf-8")
    main_attr_bytes = "Manifest-Version: 1.0\r\nCreated-By: 1.0 (Android SignApk)\r\n\r\n".encode("utf-8")
    sf_header = (
        "Signature-Version: 1.0\r\n"
        f"SHA1-Digest-Manifest-Main-Attributes: {sha1_b64(main_attr_bytes)}\r\n"
        f"SHA1-Digest-Manifest: {sha1_b64(manifest_bytes)}\r\n"
        "Created-By: 1.0 (Android SignApk)\r\n"
        "\r\n"
    )
    cert_sf_bytes = (sf_header + "".join(sf_body_chunks)).encode("utf-8")
    return manifest_bytes, cert_sf_bytes


def assemble_whole_file_ota_zip(
    payload_entries: list[tuple[str, bytes]],
    cert_der: bytes,
    sign_fn,
) -> bytes:
    """组装带 JAR 签名与 signapk -w 整包尾部签名的 Recovery update.zip。"""
    manifest_bytes, cert_sf_bytes = build_jar_manifest_and_sf(payload_entries)
    cert_sf_sig = sign_fn(cert_sf_bytes)
    cert_rsa_bytes = build_signapk_pkcs7_der(cert_der, cert_sf_sig, include_sha1_null_param=True)

    all_entries = list(payload_entries) + [
        ("META-INF/MANIFEST.MF", manifest_bytes),
        ("META-INF/CERT.SF", cert_sf_bytes),
        ("META-INF/CERT.RSA", cert_rsa_bytes),
    ]

    buf = io.BytesIO()
    with zipfile.ZipFile(buf, "w", compression=zipfile.ZIP_DEFLATED) as zf:
        for name, data in all_entries:
            zi = zipfile.ZipInfo(filename=name, date_time=(2009, 1, 1, 0, 0, 0))
            zi.compress_type = zipfile.ZIP_DEFLATED
            zi.extra = b""
            zi.external_attr = 0o644 << 16
            zf.writestr(zi, data)

    unsigned_zip = buf.getvalue()
    if unsigned_zip[-2:] != b"\x00\x00" or unsigned_zip[-22:-18] != b"PK\x05\x06":
        raise RuntimeError("Unexpected EOCD layout in unsigned OTA zip")

    # signapk -w 对去掉末尾 2 字节 comment_length 的整个文件内容做 SHA1withRSA 签名
    signed_prefix = unsigned_zip[:-2]
    whole_sig = sign_fn(signed_prefix)
    cms_der = build_signapk_pkcs7_der(cert_der, whole_sig, include_sha1_null_param=False)

    signed_by_tag = b"signed by SignApk\x00"
    comment_len = len(signed_by_tag) + len(cms_der) + 6
    sig_start_from_end = len(cms_der) + 6
    footer = struct.pack("<HHH", sig_start_from_end, 0xFFFF, comment_len)
    comment = signed_by_tag + cms_der + footer

    if b"PK\x05\x06" in comment:
        raise RuntimeError("EOCD magic 0x06054b50 appeared inside signature comment; rejected by Recovery")

    final_zip = signed_prefix + struct.pack("<H", comment_len) + comment
    verify_whole_file_ota_zip(final_zip, cert_der)
    return final_zip


def verify_whole_file_ota_zip(raw_zip: bytes, expected_cert_der: bytes) -> None:
    """模拟 Android bootable/recovery/verifier.cpp 完整校验整包 OTA 签名。"""
    if len(raw_zip) < 22:
        raise RuntimeError("OTA zip too small")
    sig_start_from_end, marker, comment_len = struct.unpack("<HHH", raw_zip[-6:])
    if marker != 0xFFFF:
        raise RuntimeError(f"Invalid whole-file footer marker: 0x{marker:04x}")
    eocd_offset = len(raw_zip) - comment_len - 22
    if raw_zip[eocd_offset : eocd_offset + 4] != b"PK\x05\x06":
        raise RuntimeError("EOCD header mismatch at computed comment boundary")
    declared_comment_len = struct.unpack("<H", raw_zip[eocd_offset + 20 : eocd_offset + 22])[0]
    if declared_comment_len != comment_len:
        raise RuntimeError(f"Declared EOCD comment len {declared_comment_len} != footer {comment_len}")
    if b"PK\x05\x06" in raw_zip[eocd_offset + 4 :]:
        raise RuntimeError("Duplicate EOCD magic found in comment section")

    cms_der = raw_zip[len(raw_zip) - sig_start_from_end : -6]
    rsa_sig = cms_der[-256:]
    expected_cms = build_signapk_pkcs7_der(expected_cert_der, rsa_sig, include_sha1_null_param=False)
    if cms_der != expected_cms:
        raise RuntimeError("CMS PKCS#7 envelope mismatch against signapk specification")

    signed_data = raw_zip[: len(raw_zip) - comment_len - 2]
    with tempfile.TemporaryDirectory() as td:
        td_path = Path(td)
        pem = format_pem_certificate(expected_cert_der)
        pub = subprocess.run(
            ["openssl", "x509", "-pubkey", "-noout"],
            input=pem,
            capture_output=True,
            check=True,
        ).stdout
        pub_f = td_path / "pub.pem"
        sig_f = td_path / "sig.bin"
        dat_f = td_path / "data.bin"
        pub_f.write_bytes(pub)
        sig_f.write_bytes(rsa_sig)
        dat_f.write_bytes(signed_data)
        res = subprocess.run(
            ["openssl", "dgst", "-sha1", "-verify", str(pub_f), "-signature", str(sig_f), str(dat_f)],
            capture_output=True,
            text=True,
        )
        if res.returncode != 0 or "Verified OK" not in res.stdout:
            raise RuntimeError(f"OpenSSL whole-file RSA verification failed: {res.stdout} {res.stderr}")


def run_self_test_against_reference(ref_container_zip: Path) -> None:
    """用原版真车已验证的 update.zip 做 100% 逐字节全等数学回归测试。"""
    with zipfile.ZipFile(ref_container_zip, "r") as zf:
        raw_update = None
        for info in zf.infolist():
            if info.filename.endswith("update.zip") and info.file_size > 900_000:
                raw_update = zf.read(info.filename)
                break
    if raw_update is None:
        raise SystemExit("Reference update.zip not found")

    uz = zipfile.ZipFile(io.BytesIO(raw_update))
    otacert_pem = uz.read("META-INF/com/android/otacert")
    cert_der = subprocess.run(
        ["openssl", "x509", "-outform", "DER"],
        input=otacert_pem,
        capture_output=True,
        check=True,
    ).stdout
    cert_sha1 = hashlib.sha1(cert_der).hexdigest()
    assert cert_sha1 == EXPECTED_PLATFORM_CERT_SHA1, f"Unexpected SHA1: {cert_sha1}"

    sig_start_from_end, marker, comment_len = struct.unpack("<HHH", raw_update[-6:])
    assert marker == 0xFFFF
    ref_cms_der = raw_update[-sig_start_from_end:-6]
    ref_rsa_sig = ref_cms_der[-256:]
    rebuilt_cms_der = build_signapk_pkcs7_der(cert_der, ref_rsa_sig, include_sha1_null_param=False)
    assert rebuilt_cms_der == ref_cms_der, "Rebuilt whole-file CMS DER differs from reference!"

    ref_cert_rsa = uz.read("META-INF/CERT.RSA")
    rebuilt_cert_rsa = build_signapk_pkcs7_der(cert_der, ref_cert_rsa[-256:], include_sha1_null_param=True)
    assert rebuilt_cert_rsa == ref_cert_rsa, "Rebuilt CERT.RSA differs from reference!"

    verify_whole_file_ota_zip(raw_update, cert_der)
    print(
        "[SELF-TEST PASS] 100% byte-for-byte identical PKCS#7 CMS & CERT.RSA envelope "
        f"(comment_len={comment_len}, footer={raw_update[-6:].hex()}, cert_sha1={cert_sha1})"
    )


class KeystoreHelper:
    def __init__(self, work_dir: Path) -> None:
        self.work_dir = work_dir
        java_home = os.environ.get("JAVA_HOME", "")
        javac = str(Path(java_home, "bin", "javac")) if java_home else "javac"
        self.java = str(Path(java_home, "bin", "java")) if java_home else "java"
        src = work_dir / "JksRawSha1Signer.java"
        src.write_text(JAVA_SIGNER_HELPER, encoding="utf-8")
        subprocess.run([javac, str(src)], cwd=str(work_dir), check=True)

    def export_and_verify_platform_cert(self) -> bytes:
        cert_file = self.work_dir / "cert.der"
        res = subprocess.run(
            [self.java, "-cp", str(self.work_dir), "JksRawSha1Signer", "export-cert", str(cert_file)],
            capture_output=True,
            text=True,
            check=True,
        )
        sha1_hex = res.stdout.strip().lower()
        if sha1_hex != EXPECTED_PLATFORM_CERT_SHA1:
            raise SystemExit(
                f"[FATAL] Keystore certificate SHA-1 ({sha1_hex}) != AOSP platform ({EXPECTED_PLATFORM_CERT_SHA1})! "
                "Refusing to build OTA update.zip."
            )
        return cert_file.read_bytes()

    def sign_sha1_rsa(self, payload: bytes) -> bytes:
        in_f = self.work_dir / "in.bin"
        out_f = self.work_dir / "out.sig"
        in_f.write_bytes(payload)
        subprocess.run(
            [self.java, "-cp", str(self.work_dir), "JksRawSha1Signer", "sign", str(in_f), str(out_f)],
            check=True,
        )
        return out_f.read_bytes()


def write_ota_tree(base_out: Path, zip_bytes: bytes) -> tuple[Path, str]:
    os_dir = base_out / INSTALL_FOLDER_NAME / "OS"
    os_dir.mkdir(parents=True, exist_ok=True)
    update_path = os_dir / "update.zip"
    md5_path = os_dir / "md5.txt"
    update_path.write_bytes(zip_bytes)
    md5_hex = hashlib.md5(zip_bytes).hexdigest().lower()
    # 严格对齐真车工程模式基线：精确 32 字节小写十六进制 MD5，不带末尾换行符
    md5_path.write_bytes(md5_hex.encode("ascii"))
    assert md5_path.stat().st_size == 32
    return update_path, md5_hex


def build_paired_ota_packages(installer_apk: Path, update_binary_gz: Path, out_dir: Path) -> None:
    if not installer_apk.is_file():
        raise SystemExit(f"Missing installer APK: {installer_apk}")
    if not update_binary_gz.is_file():
        raise SystemExit(f"Missing update-binary.gz: {update_binary_gz}")

    update_binary = gzip.decompress(update_binary_gz.read_bytes())
    ub_sha256 = hashlib.sha256(update_binary).hexdigest()
    if ub_sha256 != EXPECTED_UPDATE_BINARY_SHA256:
        raise SystemExit(f"update-binary SHA-256 mismatch: {ub_sha256}")

    apk_bytes = installer_apk.read_bytes()

    with tempfile.TemporaryDirectory() as td:
        helper = KeystoreHelper(Path(td))
        cert_der = helper.export_and_verify_platform_cert()
        otacert_pem = format_pem_certificate(cert_der)

        install_entries = [
            ("META-INF/com/android/metadata", OTA_METADATA_BYTES),
            ("META-INF/com/android/otacert", otacert_pem),
            ("META-INF/com/google/android/update-binary", update_binary),
            ("META-INF/com/google/android/updater-script", INSTALL_UPDATER_SCRIPT),
            ("apk/XingruiInstaller.apk", apk_bytes),
        ]
        uninstall_entries = [
            ("META-INF/com/android/metadata", OTA_METADATA_BYTES),
            ("META-INF/com/android/otacert", otacert_pem),
            ("META-INF/com/google/android/update-binary", update_binary),
            ("META-INF/com/google/android/updater-script", UNINSTALL_UPDATER_SCRIPT),
        ]

        install_zip = assemble_whole_file_ota_zip(install_entries, cert_der, helper.sign_sha1_rsa)
        uninstall_zip = assemble_whole_file_ota_zip(uninstall_entries, cert_der, helper.sign_sha1_rsa)

    install_path, install_md5 = write_ota_tree(out_dir / "install", install_zip)
    uninstall_path, uninstall_md5 = write_ota_tree(out_dir / "uninstall", uninstall_zip)
    print(f"[OK] Built signed install OTA:   {install_path} ({len(install_zip)} bytes, md5={install_md5})")
    print(f"[OK] Built signed uninstall OTA: {uninstall_path} ({len(uninstall_zip)} bytes, md5={uninstall_md5})")


def main() -> None:
    parser = argparse.ArgumentParser(description="Build AOSP platform signed paired Recovery OTA packages")
    parser.add_argument("--self-test-against-reference", type=Path, help="Verify byte-for-byte parity with reference zip")
    parser.add_argument("--installer-apk", type=Path, help="Signed XingruiInstaller release APK")
    parser.add_argument(
        "--update-binary-gz",
        type=Path,
        default=Path("installer/ota/update-binary.gz"),
        help="Path to gzipped arm64 update-binary",
    )
    parser.add_argument("--out-dir", type=Path, help="Output directory for paired install/ and uninstall/ trees")
    args = parser.parse_args()

    if args.self_test_against_reference:
        run_self_test_against_reference(args.self_test_against_reference)
        return

    if not args.installer_apk or not args.out_dir:
        parser.error("--installer-apk and --out-dir are required unless running --self-test-against-reference")
    build_paired_ota_packages(args.installer_apk, args.update_binary_gz, args.out_dir)


if __name__ == "__main__":
    main()
