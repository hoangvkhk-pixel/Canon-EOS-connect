import SwiftUI
import ImageCaptureCore

struct ContentView: View {
    @EnvironmentObject var store: CameraStore
    var body: some View {
        VStack(spacing: 0) {
            HStack {
                Picker("Camera", selection: Binding(get: { store.current }, set: { if let c = $0 { store.open(c) } })) {
                    ForEach(store.cameras, id: \.self) { Text($0.name ?? "Camera").tag(Optional($0)) }
                }.frame(maxWidth: 260)
                Button("Chọn tất cả") { store.selection = Set(store.files.compactMap { $0.name }) }
                Spacer()
                Button("Thư mục: \(store.destination.lastPathComponent)") { store.chooseDestination() }
                Button("Tải \(store.selection.count) tệp") { store.downloadSelected() }
                    .disabled(store.selection.isEmpty || store.busy)
            }.padding(8)
            Divider()
            ScrollView {
                LazyVGrid(columns: [GridItem(.adaptive(minimum: 130), spacing: 4)], spacing: 4) {
                    ForEach(store.files, id: \.self) { f in
                        let name = f.name ?? ""
                        ZStack(alignment: .topTrailing) {
                            Group {
                                if let t = f.thumbnail { Image(decorative: t, scale: 1).resizable().scaledToFill() }
                                else { Color.gray.opacity(0.2).overlay(Text(name).font(.caption)).onAppear { f.requestThumbnail() } }
                            }
                            .frame(width: 130, height: 130).clipped()
                            .opacity(store.selection.contains(name) ? 0.5 : 1)
                            if store.selection.contains(name) { Image(systemName: "checkmark.circle.fill").padding(4) }
                        }
                        .onTapGesture { if !store.selection.insert(name).inserted { store.selection.remove(name) } }
                    }
                }.padding(4)
            }
            Divider()
            HStack { if store.busy { ProgressView().controlSize(.small) }; Text(store.status).font(.caption); Spacer() }.padding(8)
        }
    }
}
