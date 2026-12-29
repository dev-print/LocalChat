import AppKit
import CoreGraphics
import Foundation

let outputPath = CommandLine.arguments.count > 1
    ? CommandLine.arguments[1]
    : "LocalChat/Assets.xcassets/AppIcon.appiconset/AppIcon-1024.png"

let size = 1024
let colorSpace = CGColorSpaceCreateDeviceRGB()
guard let ctx = CGContext(
    data: nil,
    width: size,
    height: size,
    bitsPerComponent: 8,
    bytesPerRow: 0,
    space: colorSpace,
    bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue
) else {
    fatalError("Failed to create CGContext")
}

// Gradient background (#4F46E5 -> #7C3AED)
let colors = [
    CGColor(red: 79.0/255.0, green: 70.0/255.0, blue: 229.0/255.0, alpha: 1.0),
    CGColor(red: 124.0/255.0, green: 58.0/255.0, blue: 237.0/255.0, alpha: 1.0)
] as CFArray
if let gradient = CGGradient(colorsSpace: colorSpace, colors: colors, locations: [0.0, 1.0]) {
    ctx.drawLinearGradient(
        gradient,
        start: CGPoint(x: 0, y: size),
        end: CGPoint(x: size, y: 0),
        options: []
    )
}

// Scale Android 108dp viewport coordinates to 1024px (flipped Y)
let s = CGFloat(size) / 108.0
func pt(_ x: CGFloat, _ y: CGFloat) -> CGPoint {
    CGPoint(x: x * s, y: (108.0 - y) * s)
}

// White rounded chat bubble with tail
let bubble = CGMutablePath()
let rect = CGRect(x: 20 * s, y: (108 - 75) * s, width: 68 * s, height: 44 * s)
bubble.addRoundedRect(in: rect, cornerWidth: 10 * s, cornerHeight: 10 * s)

let tail = CGMutablePath()
tail.move(to: pt(30, 71))
tail.addLine(to: pt(47, 71))
tail.addLine(to: pt(30, 86))
tail.closeSubpath()

ctx.setFillColor(CGColor(red: 1, green: 1, blue: 1, alpha: 1))
ctx.addPath(bubble)
ctx.fillPath()
ctx.addPath(tail)
ctx.fillPath()

// Dot inside bubble
ctx.setFillColor(CGColor(red: 79.0/255.0, green: 70.0/255.0, blue: 229.0/255.0, alpha: 1.0))
ctx.fillEllipse(in: CGRect(x: 51 * s, y: (108 - 66) * s, width: 6 * s, height: 6 * s))

// Inner Wi-Fi arc
ctx.setStrokeColor(CGColor(red: 79.0/255.0, green: 70.0/255.0, blue: 229.0/255.0, alpha: 1.0))
ctx.setLineWidth(3.6 * s)
ctx.setLineCap(.round)
let innerArc = CGMutablePath()
innerArc.addArc(center: pt(54, 64), radius: 11.5 * s, startAngle: CGFloat.pi * 0.25, endAngle: CGFloat.pi * 0.75, clockwise: false)
ctx.addPath(innerArc)
ctx.strokePath()

// Outer Wi-Fi arc
ctx.setStrokeColor(CGColor(red: 124.0/255.0, green: 58.0/255.0, blue: 237.0/255.0, alpha: 1.0))
let outerArc = CGMutablePath()
outerArc.addArc(center: pt(54, 64), radius: 20.5 * s, startAngle: CGFloat.pi * 0.25, endAngle: CGFloat.pi * 0.75, clockwise: false)
ctx.addPath(outerArc)
ctx.strokePath()

guard let image = ctx.makeImage() else {
    fatalError("Failed to create CGImage")
}

let rep = NSBitmapImageRep(cgImage: image)
guard let pngData = rep.representation(using: .png, properties: [:]) else {
    fatalError("Failed to encode PNG")
}

let url = URL(fileURLWithPath: outputPath)
try FileManager.default.createDirectory(at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
try pngData.write(to: url)
print("Generated icon at \(outputPath)")
