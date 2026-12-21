import Foundation
import LosergridKit

@main struct Check {
    @MainActor static func main() async throws {
        let org = ProcessInfo.processInfo.environment["LG_ORG"]!
        func require(_ ok: Bool, _ note: String) throws {
            if !ok { throw NSError(domain: "DiveLiveCheck", code: 1, userInfo: [NSLocalizedDescriptionKey: note]) }
            print("PASS: " + note)
        }
        let alex = DiveStore(defaults: UserDefaults(suiteName: "DiveLiveAlex")!)
        let mia = DiveStore(defaults: UserDefaults(suiteName: "DiveLiveMia")!)
        for store in [alex, mia] { store.organization = org }
        let password = ProcessInfo.processInfo.environment["DIVE_PASSWORD"] ?? "dive-demo-only"
        await alex.login(username: "alex", password: password)
        try require(alex.error == nil && alex.isLive, "Alex app-state login: \(alex.error ?? "ok")")
        await mia.login(username: "mia", password: password)
        try require(mia.error == nil && mia.isLive, "Mia app-state login: \(mia.error ?? "ok")")
        try require(alex.places.count == 5 && alex.people.count == 5, "live geo query and user reads")
        let place = alex.places[0]
        if alex.favorites.contains(place.id) {
            await alex.toggleFavorite(place)
            try require(alex.error == nil && !alex.favorites.contains(place.id), "clear previous favorite")
        }
        await alex.toggleFavorite(place)
        try require(alex.error == nil && alex.favorites.contains(place.id), "save favorite connection")
        await alex.refresh()
        try require(alex.error == nil && alex.favorites.contains(place.id), "favorite survives reload")
        let marker = "Live proof " + UUID().uuidString
        await alex.checkIn(place, message: marker)
        try require(alex.error == nil, "post Alex check-in")
        await mia.refresh()
        try require(mia.error == nil && mia.visits.contains { $0.content == marker }, "Mia loads Alex check-in from server")
        var found = false
        for _ in 0..<20 {
            let page = try await mia.client!.feed(owner: "mia", as: Visit.self)
            if page.entities.contains(where: { $0.content == marker }) { found = true; break }
            try await Task.sleep(for: .milliseconds(250))
        }
        try require(found, "server feed fan-out reaches Mia")
        do {
            let _: LGPage<Visit> = try await alex.client!.save(["users", "mia", "activities"], value: Visit(verb: "checkin", username: "mia", place: place.id, content: "Must reject", published: 0, expiresAt: 0))
            try require(false, "reject another user's activity write")
        } catch LGError.http(let status, _, _) { try require(status == 403, "reject another user's activity write") }
        let resumed = DiveStore(defaults: UserDefaults(suiteName: "DiveLiveRestart")!)
        resumed.organization = org
        await resumed.login(username: "alex", password: password)
        try require(resumed.error == nil && resumed.favorites.contains(place.id) && resumed.visits.contains { $0.content == marker }, "new app-state login reloads favorite and activity")
        try require(!Samples.active(mia.visits, at: Date().addingTimeInterval(7300)).contains { $0.content == marker }, "client clock expiry hides check-in (simulated future)")
        print("Live app-state checks complete. This is not a simulator UI walkthrough or a server restart test.")
    }
}
