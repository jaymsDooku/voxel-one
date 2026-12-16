import Foundation

/// Periodic refreshes use the display clock, with no sleeping tasks or retained requests.
struct StatePollBackoff {
    struct Busy: Error {}
    private var attempts=0
    private(set) var retryAt:TimeInterval=0

    static func isBusy(route:String,status:Int,message:String?) -> Bool {
        guard route=="state" else{return false}
        return (status==429 && message=="Terrain busy") || (status==503 && message=="Snapshot busy")
    }

    mutating func postpone(now:TimeInterval,jitter:TimeInterval) -> Bool {
        let delays:[TimeInterval]=[3,6,12]
        guard attempts<delays.count else{return false}
        retryAt=now+delays[attempts]+jitter
        attempts+=1
        return true
    }

    mutating func reset(){self=StatePollBackoff()}
}

/// Tokens and passwords stay in process memory. URLSession uses normal system TLS trust.
@MainActor
final class Gateway {
    private let root:URL
    private let session:URLSession
    private var token=""
    private var sequence:Int64=0
    private var baseline:Snapshot?
    private var generation=0
    init(address:String) throws {
        guard let url=URL(string:address),let host=url.host,url.user==nil,url.password==nil,url.query==nil,url.fragment==nil,
              url.scheme=="https" || (url.scheme=="http" && ["127.0.0.1","localhost","::1"].contains(host)) else {throw GameError.invalidAddress}
        root=url
        let config=URLSessionConfiguration.ephemeral;config.timeoutIntervalForRequest=15;config.timeoutIntervalForResource=120;config.httpCookieStorage=nil;config.urlCache=nil
        session=URLSession(configuration:config)
    }
    private func post(_ route:String,_ body:[String:Any],periodic:Bool=false) async throws -> Data {
        var request=URLRequest(url:root.appendingPathComponent("mobile/v1/\(route)"));request.httpMethod="POST"
        // Login includes TLS account handshake and the first full terrain snapshot.
        request.timeoutInterval = route=="action" ? 90 : route=="login" ? 60 : 15
        request.httpBody=try JSONSerialization.data(withJSONObject:body);request.setValue("application/json",forHTTPHeaderField:"Content-Type")
        if !token.isEmpty {request.setValue("Bearer \(token)",forHTTPHeaderField:"Authorization")}
        let data:Data;let response:URLResponse
        do {(data,response)=try await session.data(for:request)}
        catch let error as URLError {
            // Fixed public messages contain no URL, account, token or raw transport detail.
            switch error.code {
            case .timedOut:throw GameError.message("Game request timed out. Try signing in again.")
            case .cannotConnectToHost,.cannotFindHost,.dnsLookupFailed:throw GameError.message("Cannot reach the game gateway.")
            case .networkConnectionLost,.notConnectedToInternet:throw GameError.message("Game network connection lost.")
            case .secureConnectionFailed,.serverCertificateUntrusted,.serverCertificateHasBadDate,.serverCertificateNotYetValid,.serverCertificateHasUnknownRoot:throw GameError.message("Game HTTPS certificate could not be verified.")
            default:throw GameError.message("Game network request failed.")
            }
        }
        guard data.count<=8_000_000 else {throw GameError.invalidWorld}
        guard let http=response as? HTTPURLResponse else {throw GameError.message("No game server response.")}
        guard http.statusCode==200 else {
            let error=(try? JSONSerialization.jsonObject(with:data)) as? [String:String]
            if periodic && StatePollBackoff.isBusy(route:route,status:http.statusCode,message:error?["error"]){
                throw StatePollBackoff.Busy()
            }
            throw GameError.message(error?["error"] ?? "Game server unavailable.")
        }
        return data
    }
    func login(game:String,username:String,password:String,register:Bool) async throws -> Snapshot {
        generation+=1
        let current=generation
        baseline=nil
        token=""
        struct Login:Decodable {var token:String;var state:Snapshot}
        let response=try JSONDecoder().decode(Login.self,from:await post("login",["terrainCache":true,"game":game,"username":username,"password":password,"register":register]))
        guard current==generation else {throw GameError.invalidWorld}
        try response.state.validate()
        baseline=response.state
        token=response.token
        return response.state
    }
    func pose(_ world:VoxelWorld)->[String:Any] {
        sequence+=1
        return ["x":world.position.x,"y":world.position.y,"z":world.position.z,"yaw":world.yaw,"pitch":world.pitch,"sequence":sequence]
    }
    func capture(_ input:[String:Any]) async throws {
        var movement = input
        movement["capture"] = true
        _ = try await post("move", movement)
    }
    func move(_ world:VoxelWorld) async throws {
        _ = try await post("move",pose(world))
    }
    func state(_ world:VoxelWorld,focus:SCNFocus?,periodic:Bool=false) async throws -> Snapshot {
        var request=pose(world)
        if let focus=focus {request["focusX"]=focus.x;request["focusZ"]=focus.z}
        return try await snapshot("state",request,periodic:periodic)
    }
    func action(_ request:[String:Any]) async throws -> Snapshot {
        try await snapshot("action",request)
    }
    private func snapshot(_ route:String,_ body:[String:Any],periodic:Bool=false) async throws -> Snapshot {
        generation+=1
        let current=generation
        var request=body
        request["terrainCache"]=true
        request["terrainRevision"]=baseline?.terrainRevision
        var data=try await post(route,request,periodic:periodic)
        guard current==generation else {throw GameError.invalidWorld}
        let previous=baseline
        baseline=nil // A failed reconstruction forces the next read to request all cells.
        struct Header:Decodable {var terrainOmitted:Bool?}
        let omitted=try JSONDecoder().decode(Header.self,from:data).terrainOmitted==true
        if omitted {
            guard var object=try JSONSerialization.jsonObject(with:data) as? [String:Any],
                  object["cells"]==nil else {throw GameError.invalidWorld}
            object["cells"]=[[Int]]()
            data=try JSONSerialization.data(withJSONObject:object)
        }
        var result=try JSONDecoder().decode(Snapshot.self,from:data)
        if omitted {
            guard let prior=previous,let revision=prior.terrainRevision,
                  revision==result.terrainRevision,prior.bounds==result.bounds,
                  prior.game==result.game,prior.seed==result.seed,result.resetPose != true
            else {throw GameError.invalidWorld}
            result.cells=prior.cells
        }
        try result.validate()
        baseline=result
        return result
    }
    func logout() async { generation+=1;baseline=nil; _ = try? await post("logout",[:]);token="";session.invalidateAndCancel() }
}
struct SCNFocus {var x:Float;var z:Float}
