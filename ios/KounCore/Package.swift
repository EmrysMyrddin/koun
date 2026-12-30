// swift-tools-version: 6.0
import PackageDescription

let package = Package(
    name: "KounCore",
    defaultLocalization: "fr",
    platforms: [.iOS(.v18), .watchOS(.v11), .macOS(.v15)],
    products: [
        .library(name: "KounCore", targets: ["KounCore"]),
    ],
    targets: [
        .target(name: "KounCore"),
        .testTarget(name: "KounCoreTests", dependencies: ["KounCore"]),
    ]
)
