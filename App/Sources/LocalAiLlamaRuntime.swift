import Foundation
import UIKit

#if canImport(llama)
import llama
#endif

/**
 * V2 A1 Part 2: in-process llama.cpp (b13331) runtime behind the Swift host bridge.
 *
 * Loaded strictly on demand — never at app launch. One cancellable generation at a time on a
 * background queue, bounded context (1536) and output (256 tokens by default), Metal GPU
 * offload when the backend supports it with automatic CPU fallback, thermal/memory-pressure
 * degradation to nil (shared code then answers with deterministic standard search). Prompts
 * and outputs are never logged.
 *
 * The whole surface is available without the framework present (or below iOS 16.4, the
 * xcframework's MinimumOSVersion): generation simply returns nil and shared code degrades.
 * The app deployment floor stays iOS 16.0; the framework link is weak.
 */
final class LocalAiLlamaRuntime {
    static let shared = LocalAiLlamaRuntime()

    private let jobQueue = DispatchQueue(label: "kite.ai.llama", qos: .userInitiated)
    private let lock = NSLock()
    private var jobActive = false
    private var activeGeneration: Int64 = -1
    private var cancelledGeneration: Int64 = -1
    private var inactivityTimer: Timer?

    #if canImport(llama)
    private var model: OpaquePointer?
    private var context: OpaquePointer?
    private var vocab: OpaquePointer?
    private var loadedPath: String?
    #endif

    init() {
        NotificationCenter.default.addObserver(
            self,
            selector: #selector(handleMemoryWarning),
            name: UIApplication.didReceiveMemoryWarningNotification,
            object: nil
        )
    }

    @objc private func handleMemoryWarning() {
        requestUnload()
    }

    /**
     * Asynchronous unload for main-thread entry points (memory warning, inactivity timer,
     * backgrounding): cancel any running job under the lock, then free on the job queue.
     * `llama_free`/`llama_model_free` must never run on the main thread. Model removal uses
     * the synchronous path instead (waitUntilIdle + unload).
     */
    func requestUnload() {
        lock.lock()
        if jobActive {
            cancelledGeneration = activeGeneration
            lock.unlock()
            return
        }
        lock.unlock()
        jobQueue.async { self.unload() }
    }

    /// True only when the weak-linked framework exists AND the OS can load it (16.4+).
    func runtimeAvailable() -> Bool {
        #if canImport(llama)
        if #available(iOS 16.4, *) { return true }
        return false
        #else
        return false
        #endif
    }

    func cancel(generation: Int64) {
        lock.lock()
        cancelledGeneration = generation
        lock.unlock()
    }

    /** Blocks the caller until any running generation finishes (used before model removal). */
    func waitUntilIdle() {
        jobQueue.sync {}
    }

    func unload() {
        lock.lock()
        if jobActive {
            // Never free a context under a running decode: cancel and let the job unwind;
            // the host bridge waits for idle before removal, which then unloads for real.
            cancelledGeneration = activeGeneration
            lock.unlock()
            return
        }
        activeGeneration = -1
        #if canImport(llama)
        if let context {
            llama_free(context)
            self.context = nil
        }
        if let model {
            llama_model_free(model)
            self.model = nil
        }
        vocab = nil
        loadedPath = nil
        #endif
        lock.unlock()
        cancelInactivityTimer()
    }

    /**
     * Runs one generation. `completion` fires exactly once on a background queue with the raw
     * model text, or nil for every degradation (busy, thermal, timeout, cancelled, load
     * failure, below-runtime OS) — shared code turns nil into deterministic standard search.
     */
    func generate(
        prompt: String,
        maxTokens: Int,
        timeoutMs: Int64,
        generation: Int64,
        modelPath: String,
        completion: @escaping (String?) -> Void
    ) {
        jobQueue.async {
            var result: String?
            self.lock.lock()
            if self.jobActive {
                self.lock.unlock()
                completion(nil)
                return
            }
            self.jobActive = true
            self.activeGeneration = generation
            self.lock.unlock()
            self.cancelInactivityTimer()

            let finish: (String?) -> Void = { text in
                self.lock.lock()
                let wasCancelled = self.cancelledGeneration == generation
                self.jobActive = false
                self.activeGeneration = -1
                self.lock.unlock()
                if wasCancelled {
                    // A memory-warning/background unload arrived mid-job: free now that the
                    // decode has unwound, still serialized on the job queue.
                    self.jobQueue.async { self.unload() }
                } else {
                    self.armInactivityUnload()
                }
                completion(text)
            }

            guard self.runtimeAvailable() else {
                finish(nil)
                return
            }
            let thermal = ProcessInfo.processInfo.thermalState
            if thermal == .serious || thermal == .critical {
                finish(nil)
                return
            }
            let deadline = Date().addingTimeInterval(Double(timeoutMs) / 1000.0)
            #if canImport(llama)
            if #available(iOS 16.4, *) {
                result = autoreleasepool {
                    self.decodeGenerate(
                        prompt: prompt,
                        maxTokens: max(1, maxTokens),
                        generation: generation,
                        modelPath: modelPath,
                        deadline: deadline
                    )
                }
            }
            #endif
            finish(result)
        }
    }

    // MARK: - Inactivity unload (main-runloop timer, armed after each generation)

    private func armInactivityUnload() {
        DispatchQueue.main.async { [weak self] in
            guard let self else { return }
            self.cancelInactivityTimerOnMain()
            let timer = Timer(timeInterval: 180, repeats: false) { [weak self] _ in
                self?.requestUnload()
            }
            self.inactivityTimer = timer
            RunLoop.main.add(timer, forMode: .common)
        }
    }

    private func cancelInactivityTimer() {
        DispatchQueue.main.async { [weak self] in
            self?.cancelInactivityTimerOnMain()
        }
    }

    private func cancelInactivityTimerOnMain() {
        inactivityTimer?.invalidate()
        inactivityTimer = nil
    }

    private func isCancelled(generation: Int64) -> Bool {
        lock.lock()
        defer { lock.unlock() }
        return cancelledGeneration == generation || activeGeneration != generation
    }

    #if canImport(llama)
    @available(iOS 16.4, *)
    private func ensureLoaded(path: String) -> Bool {
        lock.lock()
        defer { lock.unlock() }
        if loadedPath == path, model != nil, context != nil {
            return true
        }
        // Free any previous load first (update replaced the file, or a retry after failure).
        if let context {
            llama_free(context)
            self.context = nil
        }
        if let model {
            llama_model_free(model)
            self.model = nil
        }
        vocab = nil
        loadedPath = nil

        llama_backend_init()
        // Prefer full Metal offload; any load OR context-init failure retries on CPU.
        var layersToTry: [Int32] = [llama_supports_gpu_offload() ? 99 : 0]
        if layersToTry[0] != 0 {
            layersToTry.append(0)
        }
        for gpuLayers in layersToTry {
            var mparams = llama_model_default_params()
            mparams.load_mode = LLAMA_LOAD_MODE_MMAP
            mparams.n_gpu_layers = gpuLayers
            guard let loaded = llama_model_load_from_file(path, mparams) else {
                continue
            }
            var cparams = llama_context_default_params()
            cparams.n_ctx = 1536
            cparams.n_batch = 512
            let threads = Int32(max(1, ProcessInfo.processInfo.activeProcessorCount - 2))
            cparams.n_threads = threads
            cparams.n_threads_batch = threads
            cparams.no_perf = true
            guard let ctx = llama_init_from_model(loaded, cparams) else {
                // e.g. Metal context OOM: free and let the CPU attempt below take over.
                llama_model_free(loaded)
                continue
            }
            model = loaded
            context = ctx
            vocab = llama_model_get_vocab(loaded)
            loadedPath = path
            return true
        }
        return false
    }

    @available(iOS 16.4, *)
    private func decodeGenerate(
        prompt: String,
        maxTokens: Int,
        generation: Int64,
        modelPath: String,
        deadline: Date
    ) -> String? {
        guard ensureLoaded(path: modelPath) else { return nil }
        lock.lock()
        let ctx = context
        let vocab = self.vocab
        lock.unlock()
        guard let ctx, let vocab else { return nil }
        // Every generation starts from a clean KV cache; a second inference must never
        // collide with the previous run's positions.
        if let mem = llama_get_memory(ctx) {
            llama_memory_clear(mem, true)
        }

        // Tokenize with a growing buffer (llama_tokenize reports the needed size when negative).
        var tokens: [llama_token] = []
        var capacity = max(1024, prompt.utf8.count + 16)
        while true {
            tokens = [llama_token](repeating: 0, count: capacity)
            var count: Int32 = 0
            tokens.withUnsafeMutableBufferPointer { buffer in
                count = prompt.withCString { cString in
                    llama_tokenize(
                        vocab, cString, Int32(prompt.utf8.count),
                        buffer.baseAddress, Int32(capacity), true, true
                    )
                }
            }
            if count >= 0 {
                tokens.removeLast(capacity - Int(count))
                break
            }
            capacity = Int(-count)
            if Date() >= deadline || isCancelled(generation: generation) { return nil }
        }
        guard !tokens.isEmpty else { return nil }
        // The 1536-token context must hold prompt + output together; an over-long prompt is
        // truncated from the front of the token stream rather than overflowing the context.
        let promptBudget = 1536 - maxTokens
        if promptBudget <= 0 { return nil }
        if tokens.count > promptBudget {
            tokens = Array(tokens.prefix(promptBudget))
        }

        guard let batch = llama_batch_ext_init(ctx) else { return nil }
        defer { llama_batch_ext_free(batch) }
        // Feed the prompt in <=512-token chunks (n_batch); logits only on the very last
        // prompt token of the final chunk. Batch indexes come from add_token's return.
        var offset = 0
        while offset < tokens.count {
            llama_batch_ext_clear(batch)
            let chunkEnd = min(offset + 512, tokens.count)
            let isFinalChunk = chunkEnd == tokens.count
            for index in offset..<chunkEnd {
                let idx = llama_batch_ext_add_token(batch, 0, tokens[index])
                var pos = llama_pos(Int32(index))
                llama_batch_ext_set_pos(batch, idx, &pos)
                llama_batch_ext_set_output_logits(
                    batch, idx, isFinalChunk && index == tokens.count - 1
                )
            }
            if llama_process(ctx, LLAMA_PROCESS_TYPE_DECODE, batch) != 0 {
                return nil
            }
            if Date() >= deadline || isCancelled(generation: generation) { return nil }
            offset = chunkEnd
        }

        guard let sampler = llama_sampler_chain_init(llama_sampler_chain_default_params()) else {
            return nil
        }
        defer { llama_sampler_free(sampler) }
        llama_sampler_chain_add(sampler, llama_sampler_init_greedy())

        var pieces: [UInt8] = []
        var generated = 0
        while generated < maxTokens {
            if Date() >= deadline || isCancelled(generation: generation) {
                return pieces.isEmpty ? nil : String(decoding: pieces, as: UTF8.self)
            }
            let token = llama_sampler_sample(sampler, ctx, -1)
            if llama_vocab_is_eog(vocab, token) {
                break
            }
            var buffer = [Int8](repeating: 0, count: 256)
            let written = buffer.withUnsafeMutableBufferPointer { pointer in
                llama_token_to_piece(vocab, token, pointer.baseAddress, Int32(pointer.count), 0, false)
            }
            if written > 0 {
                pieces.append(contentsOf: buffer.prefix(Int(written)).map { UInt8(bitPattern: $0) })
            }
            generated += 1
            if generated >= maxTokens { break }
            llama_batch_ext_clear(batch)
            let idx = llama_batch_ext_add_token(batch, 0, token)
            var pos = llama_pos(Int32(tokens.count + generated - 1))
            llama_batch_ext_set_pos(batch, idx, &pos)
            llama_batch_ext_set_output_logits(batch, idx, true)
            if llama_process(ctx, LLAMA_PROCESS_TYPE_DECODE, batch) != 0 {
                break
            }
        }
        if pieces.isEmpty { return nil }
        return String(decoding: pieces, as: UTF8.self)
    }
    #endif
}
