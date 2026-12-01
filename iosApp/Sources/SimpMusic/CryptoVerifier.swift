import ComposeApp
import CryptoKit
import Foundation

/// Ed25519 checks for Kotlin's live-content loader (LiveConfig): a file from GitHub is applied
/// only when it was signed with the private key that matches the public key built into the app.
final class CryptoVerifier: NSObject, DomainNativeSignatureVerifier, Sendable {
    func verifyEd25519(publicKeyBase64: String, message: String, signatureBase64: String) -> Bool {
        guard let keyData = Data(base64Encoded: publicKeyBase64),
              let signature = Data(base64Encoded: signatureBase64),
              let key = try? Curve25519.Signing.PublicKey(rawRepresentation: keyData)
        else { return false }
        return key.isValidSignature(signature, for: Data(message.utf8))
    }
}
