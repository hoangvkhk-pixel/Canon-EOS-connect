import SwiftUI

@main
struct CanonConnectApp: App {
    @StateObject private var store = CameraStore()
    var body: some Scene {
        WindowGroup { ContentView().environmentObject(store).frame(minWidth: 720, minHeight: 480) }
    }
}
