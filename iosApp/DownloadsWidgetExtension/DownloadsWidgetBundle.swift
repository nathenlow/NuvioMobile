import WidgetKit
import SwiftUI

@main
struct DownloadsWidgetBundle: WidgetBundle {
    var body: some Widget {
        if #available(iOSApplicationExtension 16.1, *) {
            DownloadsLiveActivityWidget()
        }
    }
}
