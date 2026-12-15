// swift-tools-version:5.9
import PackageDescription

let package = Package(
    name: "Spud",
    platforms: [.macOS(.v14)],
    targets: [
        .target(name: "P10Core"),
        .executableTarget(name: "Spud", dependencies: ["P10Core"]),
        // Plain executable so the checks run with only the Command Line Tools installed.
        .executableTarget(name: "P10Checks", dependencies: ["P10Core"]),
    ]
)
