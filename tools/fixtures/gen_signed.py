"""PAdES fixtures (B-B, B-T, B-LT, B-LTA, certified + visible, modified after signing, two signatures)."""
import os, sys, io
from asn1crypto import x509 as ax509, keys as akeys, crl as acrl, ocsp as aocsp, pem
from pyhanko.sign import signers, fields, timestamps
from pyhanko.sign.timestamps.dummy_client import DummyTimeStamper
from pyhanko.sign.fields import SigFieldSpec, MDPPerm, SigSeedValueSpec
from pyhanko.sign.signers.pdf_signer import PdfSignatureMetadata
from pyhanko.pdf_utils.incremental_writer import IncrementalPdfFileWriter
from pyhanko.pdf_utils.reader import PdfFileReader
from pyhanko.pdf_utils import generic
from pyhanko_certvalidator import ValidationContext
from pyhanko.sign.timestamps import TimeStamper
from pyhanko.sign.validation import validate_pdf_signature
from pyhanko.keys import load_private_key_from_pemder
from pyhanko_certvalidator.registry import SimpleCertificateStore

F = sys.argv[1] if len(sys.argv) > 1 else "/tmp/fixtures"
P = F + "/pki"

def cert(n):
    d = open(f"{P}/{n}.crt", "rb").read()
    if pem.detect(d): _, _, d = pem.unarmor(d)
    return ax509.Certificate.load(d)

root, inter, signer_c, tsa_c, ocsp_c = (cert(n) for n in ["root", "inter", "signer", "tsa", "ocsp"])
skey = load_private_key_from_pemder(f"{P}/signer.key", None)
tkey = load_private_key_from_pemder(f"{P}/tsa.key", None)
crl = acrl.CertificateList.load(open(f"{P}/inter.crl", "rb").read())
rcrl = acrl.CertificateList.load(open(f"{P}/root.crl", "rb").read())
oc = aocsp.OCSPResponse.load(open(f"{P}/signer.ocsp", "rb").read())

signer = signers.SimpleSigner(signing_cert=signer_c, signing_key=skey, cert_registry=SimpleCertificateStore.from_certs([inter, root]))
tsr = DummyTimeStamper(tsa_cert=tsa_c, tsa_key=tkey, certs_to_embed=SimpleCertificateStore.from_certs([inter, root]))
vc = lambda: ValidationContext(trust_roots=[root], crls=[crl, rcrl], ocsps=[oc], allow_fetching=False, other_certs=[inter, ocsp_c])

def sign(src, dst, meta, ts=None, field_spec=None):
    with open(src, "rb") as f:
        w = IncrementalPdfFileWriter(f, strict=False)
        if field_spec: fields.append_signature_field(w, field_spec)
        out = io.BytesIO()
        signers.PdfSigner(meta, signer=signer, timestamper=ts).sign_pdf(w, output=out)
    open(dst, "wb").write(out.getvalue())

base = F + "/meta_full.pdf"
sign(base, F + "/signed_bb.pdf", PdfSignatureMetadata(field_name="SigBB", md_algorithm="sha256", subfilter=fields.SigSeedSubFilter.PADES,
    reason="Freigabe B-B", location="Testville", name="Test Signer", contact_info="signer@example.test"))
sign(base, F + "/signed_bt.pdf", PdfSignatureMetadata(field_name="SigBT", md_algorithm="sha256", subfilter=fields.SigSeedSubFilter.PADES, reason="B-T"), ts=tsr)
sign(base, F + "/signed_blt.pdf", PdfSignatureMetadata(field_name="SigBLT", md_algorithm="sha256", subfilter=fields.SigSeedSubFilter.PADES, reason="B-LT",
    embed_validation_info=True, validation_context=vc()), ts=tsr)
sign(base, F + "/signed_blta.pdf", PdfSignatureMetadata(field_name="Zertifizierung", md_algorithm="sha256", subfilter=fields.SigSeedSubFilter.PADES,
    reason="Zertifizierung B-LTA", location="Esch-sur-Alzette", certify=True, docmdp_permissions=MDPPerm.FILL_FORMS,
    embed_validation_info=True, validation_context=vc(), use_pades_lta=True), ts=tsr,
    field_spec=SigFieldSpec("Zertifizierung", on_page=0, box=(320, 40, 560, 120)))
sign(base, F + "/signed_pkcs7.pdf", PdfSignatureMetadata(field_name="SigPKCS7", md_algorithm="sha256", subfilter=fields.SigSeedSubFilter.ADOBE_PKCS7_DETACHED, reason="PKCS7"))

# modified after signing: B-T, then an incremental update changing /Info
src = F + "/signed_bt.pdf"
with open(src, "rb") as f:
    w = IncrementalPdfFileWriter(f, strict=False)
    info = w.root.get_object()
    w.set_info(generic.DictionaryObject({generic.NameObject("/Title"): generic.TextStringObject("Nachträglich geändert"),
                                          generic.NameObject("/Producer"): generic.TextStringObject("Fälscher 1.0")}))
    out = io.BytesIO(); w.write(out)
open(F + "/signed_modified.pdf", "wb").write(out.getvalue())

# two signatures: approval (visible, field lock) + second invisible
sign(base, F + "/_s1.pdf", PdfSignatureMetadata(field_name="Erste", md_algorithm="sha256", subfilter=fields.SigSeedSubFilter.PADES, reason="1"), ts=tsr,
     field_spec=SigFieldSpec("Erste", on_page=0, box=(40, 40, 200, 100), field_mdp_spec=fields.FieldMDPSpec(fields.FieldMDPAction.ALL)))
sign(F + "/_s1.pdf", F + "/signed_two.pdf", PdfSignatureMetadata(field_name="Zweite", md_algorithm="sha512", subfilter=fields.SigSeedSubFilter.PADES, reason="2"))
os.remove(F + "/_s1.pdf")

# sanity check with pyHanko's own validator
for n in ["signed_bb", "signed_bt", "signed_blt", "signed_blta", "signed_modified", "signed_two", "signed_pkcs7"]:
    r = PdfFileReader(open(f"{F}/{n}.pdf", "rb"), strict=False)
    st = [validate_pdf_signature(s, vc()) for s in r.embedded_regular_signatures]
    print(n, [(s.intact, s.valid, s.trusted, s.coverage.name, s.modification_level.name if s.modification_level else None) for s in st])
