import Foundation

#if canImport(FoundationModels)
import FoundationModels

/// A1b: Apple Foundation Models, checked honestly and independently (availability and
/// per-language support are separate facts; neither is inferred from the OS version alone).
@available(iOS 26.0, *)
enum LocalAiAppleFoundationEngine {
    static func status(languageCode: String) -> (available: Bool, languageSupported: Bool) {
        let model = SystemLanguageModel.default
        guard model.availability == .available else {
            return (available: false, languageSupported: false)
        }
        let supported = model.supportsLocale(Locale(identifier: languageCode))
        return (available: true, languageSupported: supported)
    }

    static func generate(prompt: String, completion: @escaping (String?) -> Void) {
        // The shared prompt is Qwen3 ChatML; Apple Foundation Models gets clean plain text
        // (special tokens stripped) so it never has to interpret another model's template.
        let plain = plainTextPrompt(prompt)
        Task {
            do {
                let session = LanguageModelSession()
                let response = try await session.respond(to: plain)
                completion(response.content)
            } catch {
                completion(nil)
            }
        }
    }

    private static func plainTextPrompt(_ prompt: String) -> String {
        prompt
            .replacingOccurrences(of: "<think>\n\n</think>\n\n", with: "")
            .replacingOccurrences(of: "<|im_start|>", with: "")
            .replacingOccurrences(of: "<|im_end|>", with: "\n")
            .trimmingCharacters(in: .whitespacesAndNewlines)
    }
}
#endif

/**
 * Always-available facade used by the host bridge. On iPhone 14 without Apple Intelligence,
 * on iOS below 26, on an SDK without Foundation Models, or for an unsupported language, this
 * reports unavailable and generates nil — shared code then uses the downloaded model or
 * deterministic standard search. There is no cloud path by construction.
 */
enum LocalAiAppleFoundationBridge {
    static func status(languageCode: String) -> (available: Bool, languageSupported: Bool) {
        #if canImport(FoundationModels)
        if #available(iOS 26.0, *) {
            return LocalAiAppleFoundationEngine.status(languageCode: languageCode)
        }
        #endif
        return (available: false, languageSupported: false)
    }

    static func generate(prompt: String, completion: @escaping (String?) -> Void) {
        #if canImport(FoundationModels)
        if #available(iOS 26.0, *) {
            LocalAiAppleFoundationEngine.generate(prompt: prompt, completion: completion)
            return
        }
        #endif
        completion(nil)
    }
}
