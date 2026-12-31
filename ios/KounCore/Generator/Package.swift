// swift-tools-version: 6.0
// The generator's command line, for ../generate.sh. Pinned: a new version may write different code.
import PackageDescription

let package = Package(
    name: "Generator",
    platforms: [.macOS(.v15)],
    dependencies: [
        .package(url: "https://github.com/apple/swift-openapi-generator", exact: "1.14.4"),
    ]
)
