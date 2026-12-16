import Foundation
import ImageCaptureCore
import AppKit

/// Wraps ImageCaptureCore: Canon cameras connected over USB-C show up as ICCameraDevice (PTP).
final class CameraStore: NSObject, ObservableObject, ICDeviceBrowserDelegate, ICCameraDeviceDelegate {
    @Published var cameras: [ICCameraDevice] = []
    @Published var current: ICCameraDevice?
    @Published var files: [ICCameraFile] = []
    @Published var selection = Set<String>()      // ICCameraFile.name
    @Published var status = "Cắm máy ảnh Canon bằng cáp USB-C"
    @Published var destination: URL = FileManager.default.urls(for: .picturesDirectory, in: .userDomainMask)[0]
    @Published var busy = false

    private let browser = ICDeviceBrowser()

    override init() {
        super.init()
        browser.delegate = self
        browser.browsedDeviceTypeMask = ICDeviceTypeMask(rawValue:
            ICDeviceTypeMask.camera.rawValue | ICDeviceLocationTypeMask.local.rawValue)!
        browser.start()
    }

    func chooseDestination() {
        let p = NSOpenPanel(); p.canChooseDirectories = true; p.canChooseFiles = false; p.canCreateDirectories = true
        if p.runModal() == .OK, let u = p.url { destination = u }
    }

    func open(_ cam: ICCameraDevice) {
        current?.requestCloseSession()
        files = []; selection = []; current = cam
        cam.delegate = self
        status = "Đang mở \(cam.name ?? "camera")…"
        cam.requestOpenSession()
    }

    func downloadSelected() {
        let targets = files.filter { selection.contains($0.name ?? "") }
        guard !targets.isEmpty else { return }
        busy = true
        var done = 0
        let group = DispatchGroup()
        for f in targets {
            group.enter()
            f.requestDownload(options: [.downloadsDirectoryURL: destination, .overwrite: false]) { [weak self] _, error in
                DispatchQueue.main.async {
                    done += 1
                    self?.status = error == nil ? "Đã tải \(done)/\(targets.count)" : "Lỗi \(f.name ?? ""): \(error!.localizedDescription)"
                }
                group.leave()
            }
        }
        group.notify(queue: .main) { [weak self] in
            self?.busy = false
            self?.status = "Xong: \(targets.count) tệp → \(self?.destination.path ?? "")"
        }
    }

    // MARK: ICDeviceBrowserDelegate
    func deviceBrowser(_ browser: ICDeviceBrowser, didAdd device: ICDevice, moreComing: Bool) {
        guard let cam = device as? ICCameraDevice else { return }
        DispatchQueue.main.async { self.cameras.append(cam); if self.current == nil { self.open(cam) } }
    }
    func deviceBrowser(_ browser: ICDeviceBrowser, didRemove device: ICDevice, moreGoing: Bool) {
        DispatchQueue.main.async {
            self.cameras.removeAll { $0 == device }
            if self.current == device { self.current = nil; self.files = []; self.status = "Đã ngắt kết nối" }
        }
    }

    // MARK: ICDeviceDelegate
    func didRemove(_ device: ICDevice) {}
    func device(_ device: ICDevice, didOpenSessionWithError error: Error?) {
        DispatchQueue.main.async { if let e = error { self.status = "Lỗi: \(e.localizedDescription)" } }
    }
    func device(_ device: ICDevice, didCloseSessionWithError error: Error?) {}
    func deviceDidBecomeReady(withCompleteContentCatalog device: ICDevice) {
        DispatchQueue.main.async { self.status = "\(self.files.count) tệp" }
    }

    // MARK: ICCameraDeviceDelegate
    func cameraDevice(_ camera: ICCameraDevice, didAdd items: [ICCameraItem]) {
        let new = items.compactMap { $0 as? ICCameraFile }
        DispatchQueue.main.async { self.files.append(contentsOf: new); self.status = "\(self.files.count) tệp" }
    }
    func cameraDevice(_ camera: ICCameraDevice, didRemove items: [ICCameraItem]) {
        DispatchQueue.main.async { self.files.removeAll { f in items.contains { $0 == f } } }
    }
    func cameraDevice(_ camera: ICCameraDevice, didReceiveThumbnail thumbnail: CGImage?, for item: ICCameraItem, error: Error?) {
        DispatchQueue.main.async { self.objectWillChange.send() }
    }
    func cameraDevice(_ camera: ICCameraDevice, didReceiveMetadata metadata: [AnyHashable: Any]?, for item: ICCameraItem, error: Error?) {}
    func cameraDevice(_ camera: ICCameraDevice, didRenameItems items: [ICCameraItem]) {}
    func cameraDeviceDidChangeCapability(_ camera: ICCameraDevice) {}
    func cameraDevice(_ camera: ICCameraDevice, didReceivePTPEvent eventData: Data) {}
    func cameraDeviceDidRemoveAccessRestriction(_ device: ICDevice) {}
    func cameraDeviceDidEnableAccessRestriction(_ device: ICDevice) {}
}
