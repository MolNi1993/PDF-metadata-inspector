"""Test PKI for signature fixtures: root → intermediate → signer (qualified hints), TSA, OCSP, CRL."""
import datetime, os, sys
from cryptography import x509
from cryptography.x509.oid import NameOID, ExtendedKeyUsageOID, ObjectIdentifier
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import rsa, ec
from cryptography.x509 import ocsp
from asn1crypto import core as acore

OUT = sys.argv[1] if len(sys.argv) > 1 else "/tmp/fixtures/pki"
os.makedirs(OUT, exist_ok=True)
now = datetime.datetime.now(datetime.timezone.utc)

def name(cn, o="PDF inspector Test PKI", ou=None, c="ZZ", l=None, email=None):
    attrs = [x509.NameAttribute(NameOID.COUNTRY_NAME, c)]
    if l: attrs.append(x509.NameAttribute(NameOID.LOCALITY_NAME, l))
    attrs.append(x509.NameAttribute(NameOID.ORGANIZATION_NAME, o))
    if ou: attrs.append(x509.NameAttribute(NameOID.ORGANIZATIONAL_UNIT_NAME, ou))
    attrs.append(x509.NameAttribute(NameOID.COMMON_NAME, cn))
    if email: attrs.append(x509.NameAttribute(NameOID.EMAIL_ADDRESS, email))
    return x509.Name(attrs)

def key(): return rsa.generate_private_key(public_exponent=65537, key_size=2048)

def save(n, cert, k=None):
    open(f"{OUT}/{n}.crt", "wb").write(cert.public_bytes(serialization.Encoding.PEM))
    if k: open(f"{OUT}/{n}.key", "wb").write(k.private_bytes(serialization.Encoding.PEM, serialization.PrivateFormat.PKCS8, serialization.NoEncryption()))

def build(subject, issuer, pub, ikey, ca=False, path=None, ku=None, eku=None, extra=(), days=3650, ski_of=None, aki_key=None):
    b = (x509.CertificateBuilder().subject_name(subject).issuer_name(issuer).public_key(pub)
         .serial_number(x509.random_serial_number()).not_valid_before(now - datetime.timedelta(days=1))
         .not_valid_after(now + datetime.timedelta(days=days))
         .add_extension(x509.BasicConstraints(ca=ca, path_length=path), critical=True)
         .add_extension(x509.SubjectKeyIdentifier.from_public_key(pub), critical=False))
    if aki_key is not None: b = b.add_extension(x509.AuthorityKeyIdentifier.from_issuer_public_key(aki_key), critical=False)
    if ku: b = b.add_extension(x509.KeyUsage(**ku), critical=True)
    if eku: b = b.add_extension(x509.ExtendedKeyUsage(eku), critical=True)
    for e, crit in extra: b = b.add_extension(e, critical=crit)
    return b.sign(ikey, hashes.SHA256())

KU_CA = dict(digital_signature=False, content_commitment=False, key_encipherment=False, data_encipherment=False, key_agreement=False, key_cert_sign=True, crl_sign=True, encipher_only=False, decipher_only=False)
KU_SIG = dict(digital_signature=True, content_commitment=True, key_encipherment=False, data_encipherment=False, key_agreement=False, key_cert_sign=False, crl_sign=False, encipher_only=False, decipher_only=False)

rk = key(); root = build(name("PDF inspector Test Root CA"), name("PDF inspector Test Root CA"), rk.public_key(), rk, ca=True, path=1, ku=KU_CA, days=7300)
ik = key(); inter = build(name("PDF inspector Test Issuing CA"), root.subject, ik.public_key(), rk, ca=True, path=0, ku=KU_CA, aki_key=rk.public_key(),
    extra=[(x509.CRLDistributionPoints([x509.DistributionPoint([x509.UniformResourceIdentifier("http://crl.example.test/root.crl")], None, None, None)]), False)])

# QCStatements: QcCompliance, QcSSCD, QcType(esign)
class QcType(acore.SequenceOf): _child_spec = acore.ObjectIdentifier
class QCStatement(acore.Sequence): _fields = [("statementId", acore.ObjectIdentifier), ("statementInfo", acore.Any, {"optional": True})]
class QCStatements(acore.SequenceOf): _child_spec = QCStatement
qc = QCStatements([
    QCStatement({"statementId": "0.4.0.1862.1.1"}),
    QCStatement({"statementId": "0.4.0.1862.1.4"}),
    QCStatement({"statementId": "0.4.0.1862.1.6", "statementInfo": QcType(["0.4.0.1862.1.6.1"])}),
]).dump()
aia = x509.AuthorityInformationAccess([
    x509.AccessDescription(x509.oid.AuthorityInformationAccessOID.OCSP, x509.UniformResourceIdentifier("http://ocsp.example.test")),
    x509.AccessDescription(x509.oid.AuthorityInformationAccessOID.CA_ISSUERS, x509.UniformResourceIdentifier("http://ca.example.test/issuing.crt"))])
cdp = x509.CRLDistributionPoints([x509.DistributionPoint([x509.UniformResourceIdentifier("http://crl.example.test/issuing.crl")], None, None, None)])
pol = x509.CertificatePolicies([x509.PolicyInformation(ObjectIdentifier("0.4.0.194112.1.2"), None)])
sk = key(); signer = build(name("Test Signer", ou="Inspection", l="Testville", email="signer@example.test"), inter.subject, sk.public_key(), ik,
    ku=KU_SIG, eku=[ExtendedKeyUsageOID.EMAIL_PROTECTION, ObjectIdentifier("1.3.6.1.5.5.7.3.36")], aki_key=ik.public_key(), days=1095,
    extra=[(x509.UnrecognizedExtension(ObjectIdentifier("1.3.6.1.5.5.7.1.3"), qc), False), (aia, False), (cdp, False), (pol, False),
           (x509.SubjectAlternativeName([x509.RFC822Name("signer@example.test")]), False)])
tk = key(); tsa = build(name("PDF inspector Test TSA"), inter.subject, tk.public_key(), ik, eku=[ExtendedKeyUsageOID.TIME_STAMPING],
    ku=dict(KU_SIG, content_commitment=False), aki_key=ik.public_key())
ok = key(); ocspc = build(name("PDF inspector Test OCSP Responder"), inter.subject, ok.public_key(), ik, eku=[ExtendedKeyUsageOID.OCSP_SIGNING],
    ku=dict(KU_SIG, content_commitment=False), aki_key=ik.public_key(),
    extra=[(x509.OCSPNoCheck(), False)])

for n, c, k in [("root", root, rk), ("inter", inter, ik), ("signer", signer, sk), ("tsa", tsa, tk), ("ocsp", ocspc, ok)]: save(n, c, k)

# CRL of the issuing CA (empty) and OCSP "good" for the signer
crl = (x509.CertificateRevocationListBuilder().issuer_name(inter.subject).last_update(now - datetime.timedelta(hours=1))
       .next_update(now + datetime.timedelta(days=7)).sign(ik, hashes.SHA256()))
open(f"{OUT}/inter.crl", "wb").write(crl.public_bytes(serialization.Encoding.DER))
rcrl = (x509.CertificateRevocationListBuilder().issuer_name(root.subject).last_update(now - datetime.timedelta(hours=1))
       .next_update(now + datetime.timedelta(days=30)).sign(rk, hashes.SHA256()))
open(f"{OUT}/root.crl", "wb").write(rcrl.public_bytes(serialization.Encoding.DER))
resp = (ocsp.OCSPResponseBuilder().add_response(cert=signer, issuer=inter, algorithm=hashes.SHA1(), cert_status=ocsp.OCSPCertStatus.GOOD,
        this_update=now - datetime.timedelta(minutes=5), next_update=now + datetime.timedelta(days=1), revocation_time=None, revocation_reason=None)
        .responder_id(ocsp.OCSPResponderEncoding.HASH, ocspc).certificates([ocspc]).sign(ok, hashes.SHA256()))
open(f"{OUT}/signer.ocsp", "wb").write(resp.public_bytes(serialization.Encoding.DER))
print("PKI written to", OUT)
