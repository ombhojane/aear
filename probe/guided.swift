import Foundation
import AVFoundation
import MediaPlayer
import AppKit

setvbuf(stdout, nil, _IOLBF, 0)
let t0 = Date()
func log(_ s: String) { print(String(format: "[%6.2fs] ", Date().timeIntervalSince(t0)) + s) }

let url = URL(fileURLWithPath: CommandLine.arguments.count > 1 ? CommandLine.arguments[1] : "silence.wav")
let player = try! AVAudioPlayer(contentsOf: url)
player.numberOfLoops = -1
player.play()

let cc = MPRemoteCommandCenter.shared()
var lastTap = Date.distantPast
var currentStep = "intro"
let steps = ["LEFT single tap","LEFT double tap","LEFT triple tap","LEFT long press, two seconds","RIGHT single tap","RIGHT double tap","RIGHT triple tap","RIGHT long press, two seconds","BOTH buds, long press together"]
func speak(_ s: String) { let p = Process(); p.executableURL = URL(fileURLWithPath: "/usr/bin/say"); p.arguments = ["-v","Samantha","-r","200",s]; try? p.run(); p.waitUntilExit() }
DispatchQueue.global().async {
  speak("Guided tap test. Do exactly what I say, once, after each instruction.")
  for s in steps { DispatchQueue.main.sync { currentStep = s }; log("--- STEP: \(s)"); speak(s); Thread.sleep(forTimeInterval: 6.5) }
  DispatchQueue.main.sync { currentStep = "end" }; speak("All done. Thank you!"); log("done"); exit(0)
}
func h(_ name: String) -> (MPRemoteCommandEvent) -> MPRemoteCommandHandlerStatus {
  return { _ in
    let gap = Date().timeIntervalSince(lastTap); lastTap = Date()
    log("[\(currentStep)] EVENT \(name)  (gap since prev \(gap < 100 ? String(format: "%.2fs", gap) : "—"))")
    NSSound(named: "Tink")?.play()
    return .success
  }
}
cc.playCommand.addTarget(handler: h("play"))
cc.pauseCommand.addTarget(handler: h("pause"))
cc.togglePlayPauseCommand.addTarget(handler: h("togglePlayPause"))
cc.nextTrackCommand.addTarget(handler: h("nextTrack"))
cc.previousTrackCommand.addTarget(handler: h("previousTrack"))
cc.stopCommand.addTarget(handler: h("stop"))
cc.skipForwardCommand.addTarget(handler: h("skipForward"))
cc.skipBackwardCommand.addTarget(handler: h("skipBackward"))
cc.seekForwardCommand.addTarget { e in log("EVENT seekForward \((e as? MPSeekCommandEvent)?.type.rawValue ?? 99)"); return .success }
cc.seekBackwardCommand.addTarget { e in log("EVENT seekBackward \((e as? MPSeekCommandEvent)?.type.rawValue ?? 99)"); return .success }
cc.changePlaybackRateCommand.addTarget { _ in log("EVENT changeRate"); return .success }

let info = MPNowPlayingInfoCenter.default()
info.nowPlayingInfo = [MPMediaItemPropertyTitle: "Omi tap probe", MPMediaItemPropertyArtist: "omisaur",
                       MPNowPlayingInfoPropertyPlaybackRate: 1.0, MPMediaItemPropertyPlaybackDuration: 3600.0]
info.playbackState = .playing

// Also watch volume changes on default output (vol up/down gestures land here, not as commands)
var outID = AudioObjectID(0); var sz = UInt32(4)
var a = AudioObjectPropertyAddress(mSelector: kAudioHardwarePropertyDefaultOutputDevice, mScope: kAudioObjectPropertyScopeGlobal, mElement: kAudioObjectPropertyElementMain)
AudioObjectGetPropertyData(AudioObjectID(kAudioObjectSystemObject), &a, 0, nil, &sz, &outID)
var va = AudioObjectPropertyAddress(mSelector: kAudioHardwareServiceDeviceProperty_VirtualMainVolume, mScope: kAudioDevicePropertyScopeOutput, mElement: kAudioObjectPropertyElementMain)
AudioObjectAddPropertyListenerBlock(outID, &va, DispatchQueue.main) { _, _ in
  var v: Float32 = 0; var s = UInt32(4); var vv = va
  AudioObjectGetPropertyData(outID, &vv, 0, nil, &s, &v)
  log("[\(currentStep)] " + String(format: "VOLUME -> %.2f", v))
}
let secs = Double(CommandLine.arguments.count > 2 ? CommandLine.arguments[2] : "75") ?? 75
log("probe live for \(Int(secs))s — tap away")
DispatchQueue.main.asyncAfter(deadline: .now() + secs) { log("done"); exit(0) }
RunLoop.main.run()
