// Draws the Spud icon. Usage: swift tools/make-icon.swift <output.iconset>
import AppKit

let rgb = CGColorSpace(name: CGColorSpace.sRGB)!
func color(_ hex: UInt32, _ alpha: CGFloat = 1) -> CGColor {
    CGColor(colorSpace: rgb, components: [CGFloat(hex >> 16 & 255) / 255, CGFloat(hex >> 8 & 255) / 255, CGFloat(hex & 255) / 255, alpha])!
}
func gradient(_ colors: [CGColor]) -> CGGradient { CGGradient(colorsSpace: rgb, colors: colors as CFArray, locations: nil)! }

/// One in-ear bud: round head over a straight stem with a filleted join, a silicone tip
/// set off by a thin gap, and a microphone slot near the end of the stem.
/// It sits left of the centre line; the other bud is the same shape turned 180 degrees.
func earbud() -> CGPath {
    let radius: CGFloat = 128, stemWidth: CGFloat = 108, fillet: CGFloat = 46
    let innerEdge: CGFloat = 497, centre = CGPoint(x: innerEdge - radius, y: 640)
    let outerEdge = innerEdge - stemWidth
    let head = CGPath(ellipseIn: CGRect(x: centre.x - radius, y: centre.y - radius, width: radius * 2, height: radius * 2), transform: nil)
    let stem = CGMutablePath()
    stem.addRoundedRect(in: CGRect(x: outerEdge, y: 244, width: stemWidth, height: 300), cornerWidth: stemWidth / 2, cornerHeight: stemWidth / 2)
    stem.addRect(CGRect(x: outerEdge, y: 400, width: stemWidth, height: centre.y - 400))

    // Fillet circle touching both the stem's outer edge and the head.
    let f = CGPoint(x: outerEdge - fillet, y: centre.y - sqrt(pow(radius + fillet, 2) - pow(outerEdge - fillet - centre.x, 2)))
    let wedge = CGMutablePath()
    wedge.addLines(between: [f, CGPoint(x: outerEdge + 10, y: f.y), CGPoint(x: outerEdge + 10, y: centre.y), centre])
    wedge.closeSubpath()
    let join = wedge.subtracting(CGPath(ellipseIn: CGRect(x: f.x - fillet, y: f.y - fillet, width: fillet * 2, height: fillet * 2), transform: nil))

    // Tip: a dome pointing outwards and slightly up, cut back to leave an even gap around the head.
    var aim = CGAffineTransform(translationX: centre.x, y: centre.y).rotated(by: .pi - 0.42)
    let dome = CGPath(roundedRect: CGRect(x: 40, y: -82, width: 172, height: 164), cornerWidth: 80, cornerHeight: 80, transform: &aim)
    let gap = radius + 16
    let tip = dome.subtracting(CGPath(ellipseIn: CGRect(x: centre.x - gap, y: centre.y - gap, width: gap * 2, height: gap * 2), transform: nil))

    let slot = CGPath(roundedRect: CGRect(x: innerEdge - stemWidth / 2 - 10, y: 290, width: 20, height: 62), cornerWidth: 10, cornerHeight: 10, transform: nil)
    return head.union(stem).union(join).subtracting(slot).union(tip)
}

/// Draws on a 1024-point canvas, origin bottom left.
func draw(_ c: CGContext) {
    let fill: CGGradientDrawingOptions = [.drawsBeforeStartLocation, .drawsAfterEndLocation]
    let tile = CGPath(roundedRect: CGRect(x: 100, y: 100, width: 824, height: 824), cornerWidth: 186, cornerHeight: 186, transform: nil)
    c.saveGState()
    c.setShadow(offset: CGSize(width: 0, height: -10), blur: 24, color: color(0x000000, 0.35))
    c.addPath(tile); c.setFillColor(color(0x1B1640)); c.fillPath()
    c.restoreGState()
    c.saveGState()
    c.addPath(tile); c.clip()
    c.drawLinearGradient(gradient([color(0x4B3BA6), color(0x15112E)]), start: CGPoint(x: 260, y: 924), end: CGPoint(x: 764, y: 100), options: fill)
    c.restoreGState()

    // Shrink slightly about the centre for breathing room inside the tile.
    var fit = CGAffineTransform(translationX: 512, y: 512).scaledBy(x: 0.92, y: 0.92).translatedBy(x: -512, y: -512)
    let left = earbud().copy(using: &fit)!
    var turn = CGAffineTransform(translationX: 1024, y: 1024).rotated(by: .pi)
    let right = left.copy(using: &turn)!
    for (path, top, bottom) in [(left, color(0xFFFFFF), color(0xCFC8F5)), (right, color(0xFFA24D), color(0xFF3B73))] {
        let box = path.boundingBox
        c.saveGState()
        c.addPath(path); c.clip()
        c.drawLinearGradient(gradient([top, bottom]), start: CGPoint(x: box.minX, y: box.maxY), end: CGPoint(x: box.maxX, y: box.minY), options: fill)
        c.restoreGState()
    }
}

let out = URL(fileURLWithPath: CommandLine.arguments[1])
try FileManager.default.createDirectory(at: out, withIntermediateDirectories: true)
for points in [16, 32, 128, 256, 512] {
    for scale in [1, 2] {
        let px = points * scale
        let c = CGContext(data: nil, width: px, height: px, bitsPerComponent: 8, bytesPerRow: 0, space: rgb,
                          bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue)!
        c.interpolationQuality = .high
        c.scaleBy(x: CGFloat(px) / 1024, y: CGFloat(px) / 1024)
        draw(c)
        let png = NSBitmapImageRep(cgImage: c.makeImage()!).representation(using: .png, properties: [:])!
        try png.write(to: out.appendingPathComponent("icon_\(points)x\(points)\(scale == 2 ? "@2x" : "").png"))
    }
}
