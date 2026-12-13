import com.android.apksig.ApkVerifier;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.security.cert.X509Certificate;

/** Host-only, never included in the APK. Trust only the two freshly generated QA identities. */
public final class CertProof {
    private static void require(boolean valid, String reason) {
        if (!valid) throw new SecurityException(reason);
    }

    private static void identity(X509Certificate actual, byte[] expected) throws Exception {
        actual.checkValidity();
        require(MessageDigest.isEqual(actual.getEncoded(), expected), "wrong ephemeral signer DER");
    }

    private static void check(Path apk, byte[] expected, boolean mobile) throws Exception {
        ApkVerifier.Result result = new ApkVerifier.Builder(apk.toFile()).build().verify();
        require(result.isVerified(), "APK signature does not verify");
        require(result.getSignerCertificates().size() == 1 && result.getSigningCertificateLineage() == null,
                "require exactly one signer with no rotation");
        identity(result.getSignerCertificates().get(0), expected);
        require(result.isVerifiedUsingV3Scheme() && result.getV3SchemeSigners().size() == 1,
                "expected one verified v3 signer");
        identity(result.getV3SchemeSigners().get(0).getCertificate(), expected);
        // API 24+ app needs v2 as well. The API 34-only observer is verified by v3.
        require(result.isVerifiedUsingV2Scheme() == mobile && result.getV2SchemeSigners().size() == (mobile ? 1 : 0),
                "unexpected v2 signing scope");
        if (mobile) identity(result.getV2SchemeSigners().get(0).getCertificate(), expected);
        require(!result.isVerifiedUsingV1Scheme() && !result.isVerifiedUsingV31Scheme() &&
                !result.isVerifiedUsingV32Scheme() && !result.isVerifiedUsingV4Scheme(), "unexpected signing scheme");
    }

    public static void main(String[] args) throws Exception {
        require(args.length == 1, "expected the QA build folder");
        Path root=Paths.get(args[0]);
        byte[] mobile=Files.readAllBytes(root.resolve("mobile.der"));
        byte[] observer=Files.readAllBytes(root.resolve("probe.der"));
        require(!MessageDigest.isEqual(mobile, observer), "shared signing identity");
        check(root.resolve("mobile.apk"), mobile, true);
        check(root.resolve("probe.apk"), observer, false);
        System.out.println("PASS verified mobile v2+v3 and observer v3; one distinct exact DER signer per QA package.");
    }
}
