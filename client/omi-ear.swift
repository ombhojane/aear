// omi-ear — earbud-triggered Gemini Live voice loop for macOS.
// Trigger: an earbud gesture (AVRCP command via MPRemoteCommandCenter) or Enter in the terminal.
// Audio: Mac built-in mic in (keeps the buds on A2DP, no HFP downgrade), Gemini voice out to the buds.
// Build: swiftc -O omi-ear.swift -o omi-ear     Run: ./omi-ear --gesture previousTrack
import Foundation
import AVFoundation
import MediaPlayer

setvbuf(stdout, nil, _IOLBF, 0)
let T0 = Date()
func log(_ s: String) { print(String(format: "[%7.2f] ", Date().timeIntervalSince(T0)) + s) }

// ---------- config ----------
var args = CommandLine.arguments.dropFirst().makeIterator()
var GESTURE = "previousTrack"
var SERVER = "http://localhost:8787"
var IDLE_CLOSE: TimeInterval = 9   // close the session after this much quiet once Omi has answered
while let a = args.next() {
  switch a {
  case "--gesture": GESTURE = args.next() ?? GESTURE
  case "--server": SERVER = args.next() ?? SERVER
  case "--idle": IDLE_CLOSE = Double(args.next() ?? "") ?? IDLE_CLOSE
  default: break
  }
}
let SECRET = ProcessInfo.processInfo.environment["OMI_DEVICE_SECRET"] ?? ""

// ---------- audio out (to the earbuds) ----------
final class Speaker {
  let engine = AVAudioEngine()
  let player = AVAudioPlayerNode()
  let fmt = AVAudioFormat(commonFormat: .pcmFormatFloat32, sampleRate: 24000, channels: 1, interleaved: false)!
  var pending = 0
  init() {
    engine.attach(player)
    engine.connect(player, to: engine.mainMixerNode, format: fmt)
    try! engine.start()
    player.play()
  }
  var isTalking: Bool { pending > 0 }
  func pcm16(_ data: Data) {
    let n = data.count / 2
    guard n > 0, let buf = AVAudioPCMBuffer(pcmFormat: fmt, frameCapacity: AVAudioFrameCount(n)) else { return }
    buf.frameLength = AVAudioFrameCount(n)
    data.withUnsafeBytes { raw in
      let s = raw.bindMemory(to: Int16.self)
      let d = buf.floatChannelData![0]
      for i in 0..<n { d[i] = Float(Int16(littleEndian: s[i])) / 32768 }
    }
    schedule(buf)
  }
  func schedule(_ buf: AVAudioPCMBuffer) {
    pending += 1
    player.scheduleBuffer(buf) { DispatchQueue.main.async { self.pending = max(0, self.pending - 1) } }
    if !player.isPlaying { player.play() }
  }
  func flush() { player.stop(); pending = 0; player.play() }
  // tiny synthesized earcons: notes in Hz, each `dur` seconds
  func earcon(_ notes: [Double], dur: Double = 0.07, vol: Float = 0.25) {
    let per = Int(24000 * dur), total = per * notes.count
    guard let buf = AVAudioPCMBuffer(pcmFormat: fmt, frameCapacity: AVAudioFrameCount(total)) else { return }
    buf.frameLength = AVAudioFrameCount(total)
    let d = buf.floatChannelData![0]
    for (k, f) in notes.enumerated() {
      for i in 0..<per {
        let t = Double(i) / 24000
        let env = min(1, Double(i) / 120) * min(1, Double(per - i) / 600)   // click-free attack/release
        d[k * per + i] = Float(sin(2 * .pi * f * t) * env) * vol
      }
    }
    schedule(buf)
  }
  func listening() { earcon([660, 990]) }        // "I'm here"
  func thinking() { earcon([523], dur: 0.05, vol: 0.12) }
  func bye() { earcon([880, 587], dur: 0.06, vol: 0.18) }
  func oops() { earcon([300, 220], dur: 0.12) }
}

// ---------- audio in (Mac mic → 16 kHz PCM16) ----------
final class Mic {
  let engine = AVAudioEngine()
  var onChunk: ((Data) -> Void)?
  var running = false
  func start() throws {
    let input = engine.inputNode
    let inFmt = input.outputFormat(forBus: 0)
    let outFmt = AVAudioFormat(commonFormat: .pcmFormatInt16, sampleRate: 16000, channels: 1, interleaved: true)!
    guard let conv = AVAudioConverter(from: inFmt, to: outFmt) else { throw NSError(domain: "mic", code: 1) }
    input.installTap(onBus: 0, bufferSize: AVAudioFrameCount(inFmt.sampleRate * 0.04), format: inFmt) { [weak self] buf, _ in
      let cap = AVAudioFrameCount(Double(buf.frameLength) * 16000 / inFmt.sampleRate) + 32
      guard let out = AVAudioPCMBuffer(pcmFormat: outFmt, frameCapacity: cap) else { return }
      var fed = false
      _ = conv.convert(to: out, error: nil) { _, status in
        if fed { status.pointee = .noDataNow; return nil }
        fed = true; status.pointee = .haveData; return buf
      }
      guard out.frameLength > 0 else { return }
      let data = Data(bytes: out.int16ChannelData![0], count: Int(out.frameLength) * 2)
      self?.onChunk?(data)
    }
    engine.prepare()
    try engine.start()
    running = true
  }
  func stop() { if running { engine.inputNode.removeTap(onBus: 0); engine.stop(); running = false } }
}

// ---------- one conversation with Gemini Live ----------
final class Session: NSObject, URLSessionWebSocketDelegate {
  let speaker: Speaker
  let mic = Mic()
  var ws: URLSessionWebSocketTask?
  var urlSession: URLSession!
  var model = "gemini-3.8-live"
  var tTrigger = Date(), tUserLast: Date?, firstAudioThisTurn = true
  var lastActivity = Date()
  var modelAnsweredOnce = false
  var closed = false
  var onClose: (() -> Void)?
  var heard = "", said = ""

  init(speaker: Speaker) { self.speaker = speaker; super.init()
    urlSession = URLSession(configuration: .default, delegate: self, delegateQueue: OperationQueue.main)
  }

  var ready = false
  var backlog: [Data] = []   // mic audio captured while the session is still connecting

  func start() {
    tTrigger = Date()
    speaker.listening()
    // open the mic immediately: the user starts talking ~0.5 s after the chirp, setup takes ~1.5 s
    mic.onChunk = { [weak self] chunk in
      DispatchQueue.main.async {
        guard let self, !self.closed else { return }
        if self.ready { self.sendAudio(chunk) } else { self.backlog.append(chunk) }
      }
    }
    do { try mic.start() } catch { log("mic failed: \(error)"); fail(); return }
    var req = URLRequest(url: URL(string: "\(SERVER)/token")!)
    req.httpMethod = "POST"; req.timeoutInterval = 5
    if !SECRET.isEmpty { req.setValue(SECRET, forHTTPHeaderField: "x-omi-secret") }
    URLSession.shared.dataTask(with: req) { data, _, err in
      DispatchQueue.main.async {
        guard let data, let j = try? JSONSerialization.jsonObject(with: data) as? [String: Any], let tok = j["token"] as? String else {
          log("token failed: \(err?.localizedDescription ?? String(data: data ?? Data(), encoding: .utf8) ?? "?")"); self.fail(); return
        }
        self.model = j["model"] as? String ?? self.model
        log(String(format: "token  +%.0f ms", Date().timeIntervalSince(self.tTrigger) * 1000))
        self.connect(token: tok)
      }
    }.resume()
  }

  func connect(token: String) {
    var c = URLComponents(string: "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1alpha.GenerativeService.BidiGenerateContentConstrained")!
    c.queryItems = [URLQueryItem(name: "access_token", value: token)]
    ws = urlSession.webSocketTask(with: c.url!)
    ws!.maximumMessageSize = 16 * 1024 * 1024
    ws!.resume()
    send(["setup": ["model": "models/\(model)"]])
    receive()
  }

  func urlSession(_ s: URLSession, webSocketTask: URLSessionWebSocketTask, didOpenWithProtocol p: String?) {
    log(String(format: "ws open +%.0f ms", Date().timeIntervalSince(tTrigger) * 1000))
  }
  func urlSession(_ s: URLSession, webSocketTask: URLSessionWebSocketTask, didCloseWith code: URLSessionWebSocketTask.CloseCode, reason: Data?) {
    let r = reason.flatMap { String(data: $0, encoding: .utf8) } ?? ""
    log("ws closed \(code.rawValue) \(r)")
    finish(sound: false)
  }

  func send(_ obj: [String: Any]) {
    guard let ws, let d = try? JSONSerialization.data(withJSONObject: obj), let s = String(data: d, encoding: .utf8) else { return }
    ws.send(.string(s)) { err in if let err, !self.closed { log("send error: \(err.localizedDescription)") } }
  }

  func sendAudio(_ chunk: Data) {
    send(["realtimeInput": ["audio": ["data": chunk.base64EncodedString(), "mimeType": "audio/pcm;rate=16000"]]])
  }

  func receive() {
    ws?.receive { [weak self] result in
      guard let self, !self.closed else { return }
      switch result {
      case .failure(let e): log("recv error: \(e.localizedDescription)"); self.finish(sound: false)
      case .success(let msg):
        var data: Data?
        switch msg { case .data(let d): data = d; case .string(let s): data = s.data(using: .utf8); @unknown default: break }
        if let data, let j = try? JSONSerialization.jsonObject(with: data) as? [String: Any] { self.handle(j) }
        self.receive()
      }
    }
  }

  func handle(_ j: [String: Any]) {
    if j["setupComplete"] != nil {
      log(String(format: "ready  +%.0f ms — talk now", Date().timeIntervalSince(tTrigger) * 1000))
      lastActivity = Date()
      // flush what the user already said while we were connecting (≈1 s chunks keep message count low)
      var merged = Data()
      for c in backlog { merged.append(c); if merged.count >= 32000 { sendAudio(merged); merged = Data() } }
      if !merged.isEmpty { sendAudio(merged) }
      log(String(format: "flushed %.1f s of buffered speech", Double(backlog.reduce(0) { $0 + $1.count }) / 32000))
      backlog = []; ready = true
      return
    }
    if let sc = j["serverContent"] as? [String: Any] {
      if let it = sc["inputTranscription"] as? [String: Any], let t = it["text"] as? String, !t.isEmpty {
        heard += t; tUserLast = Date(); lastActivity = Date()
      }
      if let ot = sc["outputTranscription"] as? [String: Any], let t = ot["text"] as? String { said += t }
      if let mt = sc["modelTurn"] as? [String: Any], let parts = mt["parts"] as? [[String: Any]] {
        for p in parts {
          if let inl = p["inlineData"] as? [String: Any], let b64 = inl["data"] as? String, let d = Data(base64Encoded: b64) {
            if firstAudioThisTurn {
              firstAudioThisTurn = false
              if !heard.isEmpty { log("you: \(heard.trimmingCharacters(in: .whitespaces))") }
              if let tu = tUserLast { log(String(format: "first audio %.0f ms after your last word", Date().timeIntervalSince(tu) * 1000)) }
            }
            speaker.pcm16(d); lastActivity = Date()
          }
        }
      }
      if (sc["interrupted"] as? Bool) == true { speaker.flush(); log("(barge-in)") }
      if (sc["turnComplete"] as? Bool) == true {
        if !said.isEmpty { log("omi: \(said.trimmingCharacters(in: .whitespaces))") }
        heard = ""; said = ""; firstAudioThisTurn = true; modelAnsweredOnce = true; lastActivity = Date()
      }
    }
    if let tc = j["toolCall"] as? [String: Any], let calls = tc["functionCalls"] as? [[String: Any]] {
      speaker.thinking()
      for c in calls { runTool(c) }
    }
    if let ga = j["goAway"] as? [String: Any] { log("goAway \(ga)") }
    if let err = j["error"] { log("server error \(err)") }
  }

  func runTool(_ c: [String: Any]) {
    let name = c["name"] as? String ?? "", id = c["id"] as? String ?? ""
    let argsObj = c["args"] as? [String: Any] ?? [:]
    log("tool → \(name) \(argsObj)")
    var req = URLRequest(url: URL(string: "\(SERVER)/tools/\(name)")!)
    req.httpMethod = "POST"; req.httpBody = try? JSONSerialization.data(withJSONObject: argsObj)
    req.setValue("application/json", forHTTPHeaderField: "content-type")
    if !SECRET.isEmpty { req.setValue(SECRET, forHTTPHeaderField: "x-omi-secret") }
    URLSession.shared.dataTask(with: req) { data, _, _ in
      let resp = (data.flatMap { try? JSONSerialization.jsonObject(with: $0) }) ?? ["error": "tool failed"]
      DispatchQueue.main.async {
        self.send(["toolResponse": ["functionResponses": [["id": id, "name": name, "response": ["result": resp]]]]])
      }
    }.resume()
  }

  // called ~4x/sec: close after quiet once Omi has said something (or 12 s if nobody spoke at all)
  func tick() {
    guard !closed else { return }
    let quiet = Date().timeIntervalSince(lastActivity)
    if !speaker.isTalking && (modelAnsweredOnce ? quiet > IDLE_CLOSE : quiet > 12) { log("quiet → closing"); finish(sound: true) }
  }

  func fail() { speaker.oops(); finish(sound: false) }
  func finish(sound: Bool) {
    guard !closed else { return }
    closed = true
    mic.stop()
    ws?.cancel(with: .normalClosure, reason: nil)
    if sound { speaker.bye() }
    onClose?()
  }
}

// ---------- app: gestures + keyboard ----------
final class App {
  let speaker = Speaker()
  var session: Session?
  var silence: AVAudioPlayer?
  var sigSource: DispatchSourceSignal?

  func toggle(from src: String) {
    if let s = session, !s.closed {
      log("⏹  \(src) → end session"); speaker.flush(); s.finish(sound: true); return
    }
    log("▶️  \(src) → Omi listening")
    let s = Session(speaker: speaker)
    s.onClose = { [weak self] in self?.session = nil; log("idle — waiting for \(GESTURE) or Enter") }
    session = s
    s.start()
  }

  func run() {
    // become "Now Playing" so earbud AVRCP buttons are delivered to us
    let wav = URL(fileURLWithPath: CommandLine.arguments[0]).deletingLastPathComponent().appendingPathComponent("silence.wav")
    if let p = try? AVAudioPlayer(contentsOf: wav) { p.numberOfLoops = -1; p.volume = 0.0; p.play(); silence = p }
    let cc = MPRemoteCommandCenter.shared()
    let map: [String: MPRemoteCommand] = [
      "previousTrack": cc.previousTrackCommand, "nextTrack": cc.nextTrackCommand,
      "togglePlayPause": cc.togglePlayPauseCommand, "play": cc.playCommand, "pause": cc.pauseCommand,
    ]
    for (name, cmd) in map {
      cmd.isEnabled = true
      cmd.addTarget { [weak self] _ in
        if name == GESTURE || (GESTURE == "togglePlayPause" && (name == "play" || name == "pause")) { self?.toggle(from: "gesture:\(name)") }
        else { log("(ignored gesture \(name))") }
        return .success
      }
    }
    let np = MPNowPlayingInfoCenter.default()
    np.nowPlayingInfo = [MPMediaItemPropertyTitle: "Omi is listening for taps", MPMediaItemPropertyArtist: "omisaur",
                         MPNowPlayingInfoPropertyPlaybackRate: 1.0, MPMediaItemPropertyPlaybackDuration: 86400.0]
    np.playbackState = .playing

    DispatchQueue.global().async {
      while readLine() != nil { DispatchQueue.main.async { self.toggle(from: "keyboard") } }
    }
    // `kill -USR1 <pid>` = same as a tap (lets other tools — hotkeys, Shortcuts, tests — trigger Omi)
    signal(SIGUSR1, SIG_IGN)
    let sig = DispatchSource.makeSignalSource(signal: SIGUSR1, queue: .main)
    sig.setEventHandler { self.toggle(from: "signal") }
    sig.resume(); sigSource = sig
    Timer.scheduledTimer(withTimeInterval: 0.25, repeats: true) { _ in self.session?.tick() }
    log("omi-ear ready · trigger = earbud \(GESTURE) or Enter · server \(SERVER)")
    RunLoop.main.run()
  }
}

let app = App()
app.run()
