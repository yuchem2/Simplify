// Composites AppIcon.icon's layers into Android adaptive-icon foregrounds (432px = 108dp @xxxhdpi).
// The full-bleed 1024 drawing goes in the 72dp the launcher mask always shows; the paper is the background colour.
// Usage: swift design/icon/make-android-icon.swift Apps/macOS/AppIcon.icon/Assets <out-dir>, then copy fg-light → drawable-nodpi/ic_launcher_foreground, fg-dark → drawable-night-nodpi/ic_launcher_foreground, fg-mono → drawable-nodpi/ic_launcher_monochrome.
import AppKit
import CoreGraphics

let args = CommandLine.arguments
let assets = URL(fileURLWithPath: args[1]), out = URL(fileURLWithPath: args[2])
let size = 432, inset = 72, shown = 288

func image(_ name: String) -> CGImage {
    let src = CGImageSourceCreateWithURL(assets.appendingPathComponent(name) as CFURL, nil)!
    return CGImageSourceCreateImageAtIndex(src, 0, nil)!
}

func write(_ layers: [String], to name: String) {
    let c = CGContext(data: nil, width: size, height: size, bitsPerComponent: 8, bytesPerRow: 0,
                      space: CGColorSpace(name: CGColorSpace.sRGB)!, bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue)!
    c.interpolationQuality = .high
    for layer in layers { c.draw(image(layer), in: CGRect(x: inset, y: inset, width: shown, height: shown)) }
    let url = out.appendingPathComponent(name)
    let dest = CGImageDestinationCreateWithURL(url as CFURL, "public.png" as CFString, 1, nil)!
    CGImageDestinationAddImage(dest, c.makeImage()!, nil)
    precondition(CGImageDestinationFinalize(dest))
}

write(["faces-light.png", "ink-light.png", "red-light.png"], to: "fg-light.png")
write(["faces-dark.png", "ink-dark.png", "red-dark.png"], to: "fg-dark.png")
// Themed icons tint one shape: the ink with the holiday mark.
write(["ink-light.png", "red-light.png"], to: "fg-mono.png")
