// Draws the adaptive-icon foreground: a dark document outline with text lines and a deep-green
// clock badge (= "recent files"), 108dp canvas, artwork inside the 66dp safe zone.
//   swift tools/make-icon.swift <res dir>   → <res>/mipmap-{mdpi…xxxhdpi}/ic_launcher_fg.png
import AppKit

let res = CommandLine.arguments.dropFirst().first ?? "res"
func color(_ hex: UInt32) -> NSColor {
    NSColor(srgbRed: CGFloat((hex >> 16) & 0xFF) / 255, green: CGFloat((hex >> 8) & 0xFF) / 255,
            blue: CGFloat(hex & 0xFF) / 255, alpha: 1)
}
let ink = color(0x14181A), green = color(0x1F6B47)

func draw(_ s: CGFloat) -> NSBitmapImageRep {
    let rep = NSBitmapImageRep(bitmapDataPlanes: nil, pixelsWide: Int(s), pixelsHigh: Int(s),
                               bitsPerSample: 8, samplesPerPixel: 4, hasAlpha: true, isPlanar: false,
                               colorSpaceName: .deviceRGB, bytesPerRow: 0, bitsPerPixel: 0)!
    NSGraphicsContext.saveGraphicsState()
    NSGraphicsContext.current = NSGraphicsContext(bitmapImageRep: rep)
    let k = s / 108                                    // 1 dp in pixels; AppKit y points up

    // Document: 30 × 38 dp, top-right corner folded.
    let x0 = 33 * k, y0 = 31 * k, w = 30 * k, h = 38 * k, fold = 9 * k, r = 3 * k
    let doc = NSBezierPath()
    doc.move(to: NSPoint(x: x0 + r, y: y0))
    doc.line(to: NSPoint(x: x0 + w - r, y: y0))
    doc.appendArc(withCenter: NSPoint(x: x0 + w - r, y: y0 + r), radius: r, startAngle: 270, endAngle: 360)
    doc.line(to: NSPoint(x: x0 + w, y: y0 + h - fold))
    doc.line(to: NSPoint(x: x0 + w - fold, y: y0 + h))
    doc.line(to: NSPoint(x: x0 + r, y: y0 + h))
    doc.appendArc(withCenter: NSPoint(x: x0 + r, y: y0 + h - r), radius: r, startAngle: 90, endAngle: 180)
    doc.line(to: NSPoint(x: x0, y: y0 + r))
    doc.appendArc(withCenter: NSPoint(x: x0 + r, y: y0 + r), radius: r, startAngle: 180, endAngle: 270)
    doc.close()
    doc.lineWidth = 3.4 * k
    doc.lineJoinStyle = .round
    ink.setStroke(); doc.stroke()
    let corner = NSBezierPath()
    corner.move(to: NSPoint(x: x0 + w - fold, y: y0 + h))
    corner.line(to: NSPoint(x: x0 + w - fold, y: y0 + h - fold))
    corner.line(to: NSPoint(x: x0 + w, y: y0 + h - fold))
    corner.lineWidth = 3.4 * k; corner.lineJoinStyle = .round
    corner.stroke()

    // Three text lines.
    ink.setFill()
    for (i, len) in [16.0, 12.0, 8.0].enumerated() {
        let ly = y0 + h - 17 * k - CGFloat(i) * 7 * k
        NSBezierPath(roundedRect: NSRect(x: x0 + 6 * k, y: ly, width: CGFloat(len) * k, height: 3 * k),
                     xRadius: 1.5 * k, yRadius: 1.5 * k).fill()
    }

    // Clock badge bottom-right, punched out with a white ring so it reads on the white background.
    let c = NSPoint(x: 64 * k, y: 38 * k), rr = 12 * k
    NSColor.white.setFill()
    NSBezierPath(ovalIn: NSRect(x: c.x - rr - 2.5 * k, y: c.y - rr - 2.5 * k,
                                width: 2 * rr + 5 * k, height: 2 * rr + 5 * k)).fill()
    green.setFill()
    NSBezierPath(ovalIn: NSRect(x: c.x - rr, y: c.y - rr, width: 2 * rr, height: 2 * rr)).fill()
    let hands = NSBezierPath()
    hands.move(to: NSPoint(x: c.x, y: c.y + 7 * k))
    hands.line(to: c)
    hands.line(to: NSPoint(x: c.x + 5.5 * k, y: c.y - 3 * k))
    hands.lineWidth = 2.8 * k; hands.lineCapStyle = .round; hands.lineJoinStyle = .round
    NSColor.white.setStroke(); hands.stroke()

    NSGraphicsContext.restoreGraphicsState()
    return rep
}

for (dir, px) in [("mdpi", 108), ("hdpi", 162), ("xhdpi", 216), ("xxhdpi", 324), ("xxxhdpi", 432)] {
    let folder = "\(res)/mipmap-\(dir)"
    try? FileManager.default.createDirectory(atPath: folder, withIntermediateDirectories: true)
    try! draw(CGFloat(px)).representation(using: .png, properties: [:])!
        .write(to: URL(fileURLWithPath: "\(folder)/ic_launcher_fg.png"))
}
