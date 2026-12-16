const revision = 'c55a7bc77cd411db10b90a1fdb5388e08fef37c8';
const files = {
  "MultiplayerServer": "distribution/src/main/java/dev/jayms/net/MultiplayerServer.java",
  "MultiplayerClient": "distribution/src/main/java/dev/jayms/net/MultiplayerClient.java",
  "MobileGateway": "distribution/src/main/java/dev/jayms/net/mobile/MobileGateway.java",
  "LocalGame": "distribution/src/main/java/dev/jayms/net/LocalGame.java",
  "Protocol": "voxel-core/src/main/java/dev/jayms/net/Protocol.java",
  "CityHistoryNetworkTest": "distribution/src/test/java/dev/jayms/CityHistoryNetworkTest.java",
  "RecipeMultiplayerTest": "distribution/src/test/java/dev/jayms/RecipeMultiplayerTest.java",
  "MultiplayerTest": "distribution/src/test/java/dev/jayms/MultiplayerTest.java",
  "RemotePlayer": "voxel-core/src/main/java/dev/jayms/net/RemotePlayer.java",
  "SecureTransport": "voxel-core/src/main/java/dev/jayms/net/SecureTransport.java",
  "CityMultiplayerTest": "distribution/src/test/java/dev/jayms/CityMultiplayerTest.java",
  "MobileGatewayTest": "distribution/src/test/java/dev/jayms/MobileGatewayTest.java",
  "Main": "distribution/src/main/java/dev/jayms/Main.java"
};
const players = ['Desktop','Server','Other player'];
const editTest = 'MultiplayerTest:525-581';
const editRequest = ['01','BLOCK','Capture the click','The client sends a request ID, the player’s pose at the instant of the click, the edit and the hotbar slot. The server can judge reach even if its last movement update is stale.','MultiplayerClient:537-549'];
const predict = ['00','Predict','Show the block locally','Once the writer accepts the request, the game saves the previous material and immediately applies the edit. The player cannot walk into the space while confirmation is in flight.','Main:1878-1886'];
const flows = {
  place: ['Place block', players, editTest, [
    editRequest, predict,
    ['11','Validate','Can this block go here?','The server checks the click pose, material, hotbar stock and empty space. The block centre must be within seven units of the player’s eye and clear of players and city structures.','MultiplayerServer:459-495'],
    ['10','INVENTORY','Spend one item','The server removes one item from the selected slot and queues the updated inventory for this player. It applies the edit to the voxel world and records it for future joins.','MultiplayerServer:496-523'],
    ['12','BLOCK + MOVE','Make the edit visible','The server broadcasts the accepted edit and the click pose to all connected peers, including the builder. Each client applies the edit when its game loop drains the event queue.','MultiplayerServer:524-525'],
    ['10','EDIT_RESULT','Confirm the final cell','The builder gets a separate receipt. The request ID clears the pending edit. A frozen copy of the server’s cell supplies the exact shape, including fractional blocks.','MultiplayerClient:363-376']
  ]],
  join: ['Join game',['Client','Server','World'], 'MultiplayerTest:490-524',[
    ['01','TLS','Verify the server','The client checks a trusted SHA-256 certificate fingerprint during the TLS handshake. Account details travel only after that connection succeeds.','SecureTransport:111-150'],
    ['01','LOGIN','Open a session','The client sends a magic number, version and login or registration details. The current server expects version 30. A client can reconnect to selected older servers advertising versions 14, 15, 22 or 29.','MultiplayerClient:141-179'],
    ['11','Reserve','One seat per account','After checking credentials, the server reserves a normalized account name. A second login for the same account or a full 32-session server stops here.','MultiplayerServer:282-325'],
    ['21','Capture','Take a consistent snapshot','Under the server lock, the joining player gets a spawn point. The server collects edits, models, players, drops, inventory, health and a city frame before writing to the socket.','MultiplayerServer:324-334'],
    ['10','Snapshot','Rebuild the world','The server sends the seed and generator version with the snapshot. The client can recreate the base terrain and layer the saved edits on top. An unsupported generator ends the join.','MultiplayerClient:72-106'],
    ['01','READY','Switch to live updates','The client acknowledges the snapshot. The server queues a READY marker to reset the player list, sends changes since capture, announces the join and starts the peer writer. This closes the gap while the snapshot travelled.','MultiplayerServer:355-392']
  ]],
  reject: ['Rejected edit',players,editTest,[
    editRequest, predict,
    ['21','BLOCK','Two players choose one space','Suppose the other player’s placement reaches the server first. Shared changes run under the server lock, so the second request sees the occupied region.','MultiplayerServer:440-478'],
    ['11','Reject','Keep the first block','The second placement fails the empty-space check. The server skips the inventory deduction and the broadcast for that request. The first player’s block stays.','MultiplayerServer:471-525'],
    ['10','EDIT_RESULT','Return the actual shape','Even on rejection, the server returns the request ID, the decision and a copy of the current cell. Restoring the original empty space would erase the winning edit.','MultiplayerServer:527-543'],
    ['00','Reconcile','Replace the prediction','The client clears the pending request and applies the server’s cell edits. If the connection drops before a result arrives, the game instead rolls back outstanding predictions locally.','Main:1108-1113']
  ]],
  move: ['Movement',players,'MultiplayerTest:410-489',[
    ['00','Sample','Read the local player','The desktop game schedules the next pose send 50 ms after this update. At normal frame rates that means at most about 20 updates per second.','Main:1210-1213'],
    ['01','MOVE','Report a pose','Movement is client-reported. The server checks the pose against the generator’s bounds, the sender’s player ID and the held model. It does not replay a stream of movement inputs.','MultiplayerServer:741-747'],
    ['11','Health','Resolve a landing','The server tracks fall height. A damaging landing updates health. At zero health the server chooses a safe spawn, restores health and queues a RESPAWN for the player.','MultiplayerServer:664-694'],
    ['12','MOVE','Share the updated pose','The server updates any city rider and broadcasts the pose. A receiving client timestamps the sample and updates the matching remote player.','MultiplayerClient:345-356'],
    ['22','Blend','Smooth uneven arrivals','RemotePlayer keeps up to 32 samples and renders 100 ms behind receipt time. It interpolates position and rotation between samples and clamps the blend at the ends.','RemotePlayer:16-50']
  ]],
  city: ['City command',['Mayor','Server','City peers'],'CityMultiplayerTest:27-80',[
    ['01','CITY_COMMAND','Ask to build a road','The desktop client queues a completion callback, then sends the city command. Callbacks are matched to replies in order.','MultiplayerClient:292-301'],
    ['11','Simulate','Run the city rules','Under the server lock, the city simulation receives the player ID and pose. A second command within 500 ms gets a wait message instead.','MultiplayerServer:440-450'],
    ['12','CITY_WORLD','Distribute changed ground','When the simulation changes terrain, the server records the edits and broadcasts batches of up to 8,192. These messages carry voxel changes separately from the city frame.','MultiplayerServer:1000-1028'],
    ['10','CITY_RESULT','Tell the mayor','The requester receives a result message. The client removes the next queued callback and delivers the message, including a refusal when the command could not run.','MultiplayerClient:338-344'],
    ['12','CITY_STATE','Refresh the shared view','The server broadcasts a city frame after the command response. It also sends a frame every second simulation tick. Ticks use elapsed time with a 100 ms delay between runs.','MultiplayerServer:696-701']
  ]],
  craft: ['Crafting',players,'RecipeMultiplayerTest:19-59',[
    ['01','CRAFT','Ask for a recipe','The client assigns a request ID and sends the recipe, batch count and pose. It waits for the result before submitting another craft.','MultiplayerClient:508-520'],
    ['11','Check stock','Make a plan first','The server rejects repeated inventory requests. It checks the recipe against the player’s inventory and calculates how many stacks would overflow onto the ground.','MultiplayerServer:549-573'],
    ['12','DROP','Share the overflow','On success the server replaces the player’s inventory. Extra stacks become ground items with unique IDs, visible to other players through DROP messages.','MultiplayerServer:574-586'],
    ['10','INVENTORY','Update the hotbar','The server sends the new inventory only on success. A rejected craft leaves the player’s inventory unchanged.','MultiplayerServer:589-591'],
    ['10','CRAFT_RESULT','Unlock the next craft','The client clears the matching pending request and displays the result. Dropping an item by hand uses this same reply type.','MultiplayerClient:407-411']
  ]],
  history: ['City history',['Client','Server','History'],'CityHistoryNetworkTest:18-55',[
    ['01','HISTORY_QUERY','Ask for a chart','History queries require protocol 30. The client records the newest request ID so a late reply cannot overwrite a more recent selection.','MultiplayerClient:241-246'],
    ['11','Schedule','Limit work per player','The server allows one history query in flight per peer and requires at least 250 ms between requests. A worker runs the query outside the shared command lock.','MultiplayerServer:408-416'],
    ['12','Query','Select a time range','The history query specifies a city, metric IDs, start and end times, resolution and a result limit. The worker encodes a result or an error for that request.','MultiplayerServer:417-425'],
    ['10','HISTORY_REPLY','Update the right chart','The client consumes the reply from the socket. When the queued event runs, only the newest matching request can change the chart data or error.','MultiplayerClient:318-322']
  ]],
  save: ['Save & rejoin',['Player','Server','Disk'],'MultiplayerTest:410-489',[
    ['01','Disconnect','Release the session','The server frees the account name, removes the peer, releases city control and tells other players that the peer left. Disconnecting alone does not force a disk write.','MultiplayerServer:638-646'],
    ['11','Autosave','Separate play from saving','The server schedules a save every 60 seconds. An orderly shutdown also calls persist. A successful placement receipt confirms an in-memory change before the next save may reach disk.','MultiplayerServer:203-216'],
    ['12','Write','Replace the save file','With a save path configured, the server writes a temporary file, tries an atomic replacement and falls back to a regular replacement. It saves city state separately.','MultiplayerServer:1032-1064'],
    ['21','Restore','Rebuild after restart','The server reads the stored terrain seed and generator version, models, edits, inventories, health and drops. It replays the edits onto the generated world and loads the city file.','MultiplayerServer:99-165'],
    ['10','Snapshot','Return to the shared world','On a fresh login the account gets a new player ID and safe spawn. The server sends the account’s inventory and health together with the world’s current state.','MultiplayerServer:324-354']
  ]],
  mobile: ['Mobile',['iPhone','Gateway','Server'],'MobileGatewayTest:25-44',[
    ['01','HTTPS','Sign in from the phone','The app posts JSON to /mobile/v1/login through an HTTPS reverse proxy. The gateway listens on loopback, by default on port 25567.','MobileGateway:228-235'],
    ['12','TLS','Use the same game server','The gateway opens one pinned MultiplayerClient for the session. The game choice selects Sandbox or City, with default ports 25565 and 25566. The game server still checks the account.','MobileGateway:72-88'],
    ['10','State','Give the phone a view','Login returns a session token and state. The gateway reconstructs terrain and edits locally, then builds a snapshot with the pose, inventory, nearby world, drops and players.','MobileGateway:169-182'],
    ['01','/action','Send a tap','An edit action checks the hotbar selection and calls the ordinary client edit method. The gateway polls for confirmation for up to two seconds. After a timeout the phone should refresh before trying again.','MobileGateway:184-195'],
    ['12','MOVE','Keep the session alive','A separate heartbeat forwards changed poses up to four times a second and repeats an unchanged pose about once a second. It can run while a snapshot is being prepared.','MobileGateway:146-156'],
    ['11','Logout','Release the connection','Explicit logout closes the client. Cleanup also expires a session after 15 minutes of HTTP inactivity. The game heartbeat does not reset that timer.','MobileGateway:29-55']
  ]]
};

const packets = [
 ['MOVE','Both','Send a pose or receive a peer’s latest pose.'],
 ['BLOCK','Both','Request an edit with a pose and slot. The server broadcasts accepted edits.'],
 ['LEAVE','To client','Remove a departing player by ID.'],
 ['READY','Both','Acknowledge the snapshot and mark the start of the refreshed roster.'],
 ['JOIN','To client','Add a player’s name and pose.'],
 ['EDIT_RESULT','To client','Resolve a pending edit with a decision and authoritative cell.'],
 ['INVENTORY','To client','Replace the local inventory and health.'],
 ['DROP','To client','Create or update a ground item. A zero count removes it.'],
 ['SWAP','To server','Exchange two inventory slots.'],
 ['RESPAWN','To client','Move the player to a safe spawn after death.'],
 ['MODEL_CREATE','To server','Submit a custom model definition and request ID.'],
 ['MODEL_DEFINE','To client','Register a shared model so peers can render it.'],
 ['MODEL_RESULT','To client','Return the model request ID, decision and message.'],
 ['CRAFT','To server','Request a recipe and batch count with the current pose.'],
 ['CRAFT_RESULT','To client','Confirm or reject crafting or an item drop by request ID.'],
 ['CITY_STATE','To client','Replace the city simulation frame.'],
 ['CITY_COMMAND','To server','Ask the simulation to apply a city action.'],
 ['CITY_WORLD','To client','Apply a batch of terrain edits from the city simulation.'],
 ['CITY_RESULT','To client','Deliver the command outcome to the requesting player.'],
 ['DROP_ITEM','To server','Request a drop from an inventory slot.'],
 ['HISTORY_QUERY','To server','Request city time series for selected IDs and a time range.'],
 ['HISTORY_REPLY','To client','Match the history request ID to a result or error.']
];
const icons = {
  desktop:'<rect x="3" y="5" width="34" height="24" rx="3"/><path d="M15 35h10m-5-6v6M9 10h22v13H9z"/>',
  server:'<rect x="5" y="5" width="30" height="13" rx="2"/><rect x="5" y="22" width="30" height="13" rx="2"/><path d="M10 11h2m4 0h2m-8 17h2m4 0h2"/>',
  world:'<path d="m20 2 16 9v18l-16 9-16-9V11zM4 11l16 9 16-9M20 20v18M12 6l16 9v10"/>',
  phone:'<rect x="10" y="2" width="20" height="36" rx="4"/><path d="M17 7h6m-5 26h4"/>',
  person:'<path d="M12 4h16v16H12zm-6 32V24h28v12M12 26v10m16-10v10M16 11v2m8-2v2"/>'
};
const $ = selector => document.querySelector(selector);
function element(tag, text, cls) {
  const node = document.createElement(tag);
  if (text) node.textContent = text;
  if (cls) node.className = cls;
  return node;
}
function source(link, location) {
  const [name, range] = location.split(':');
  link.href = 'https://github.com/jaymsDooku/voxel-one/blob/'+revision+'/'+files[name]+'#L'+range.replace('-', '-L');
  return link;
}
function link(location, prefix='') {
  return source(element('a',prefix+location.replace(':','.java · L')),location);
}
const scenarioButtons = new Map();
let active, index;
function selectStep(number) {
  const [,,test,steps] = flows[active];
  index = number;
  const [, ,title,body,code] = steps[number];
  $('#counter').textContent = 'Step '+(number+1)+' of '+steps.length;
  $('#prev').disabled = number === 0;
  $('#next').disabled = number === steps.length-1;
  $('#explanation').replaceChildren(element('h2',title),element('p',body));
  $('#references').replaceChildren(link(code),link(test,'Test · '));
  document.querySelectorAll('#sequence button').forEach((button,i) => button.setAttribute('aria-pressed',i===number));
}
function selectFlow(key) {
  active = key;
  const [,actors,,steps] = flows[key];
  scenarioButtons.forEach((button,id) => button.setAttribute('aria-pressed',id===key));
  const trace = $('#sequence');
  trace.replaceChildren();
  $('#actors').replaceChildren();
  const center = n => (Number(n)+0.5)*100/3;
  actors.forEach((actor,i) => {
    const icon = i===0 ? (key==='mobile'?'phone':'desktop') : i===1 || actor==='Server' ? 'server' : ['World','Disk','History'].includes(actor)?'world':'person';
    const cell = element('div',null,'actor');
    cell.innerHTML = '<svg aria-hidden="true" viewBox="0 0 40 40" stroke="currentColor" stroke-linejoin="round" stroke-linecap="round" stroke-width="2.2" fill="none">'+icons[icon]+'</svg>';
    cell.append(actor);
    $('#actors').append(cell);
    const guide = element('span',null,'guide');
    guide.style.left = center(i)+'%';
    trace.append(guide);
  });
  steps.forEach(([[a,b],label,title],i) => {
    const local = a===b;
    const left = local && a==='2' ? 1 : Math.min(a,b);
    const row = element('button');
    row.setAttribute('aria-label',(i+1)+'. '+actors[a]+(local?'':' to '+actors[b])+', '+label+'. '+title);
    const line = element('span',null,'line'+(local?' loop':'')+(a>b||local&&a==='2'?' reverse':''));
    line.style.left = center(left)+'%';
    line.style.width = (local?33.333:Math.abs(center(a)-center(b)))+'%';
    const tag = element('span',label,'tag');
    tag.style.left = (center(left)+parseFloat(line.style.width)/2)+'%';
    row.append(line,tag);
    row.onclick = () => selectStep(i);
    trace.append(row);
  });
  selectStep(0);
}
for (const [id,[label]] of Object.entries(flows)) {
  const button = element('button',label);
  scenarioButtons.set(id,button);
  button.onclick = () => selectFlow(id);
  $('.choices').append(button);
}
$('#prev').onclick = () => selectStep(index-1);
$('#next').onclick = () => selectStep(index+1);
selectFlow('place');
$('#explorer').hidden = false;
document.querySelectorAll('[data-code]').forEach(a => source(a,a.dataset.code));
function filterPackets(){
  const direction = $('#direction').value;
  const query = $('#query').value.trim().toLowerCase();
  const rows = [];
  packets.forEach(([name,way,description],i) => {
    if (direction && way!==direction && way!=='Both') return;
    if (/^\d+$/.test(query) ? +query!==i+1 : !(name+' '+description).toLowerCase().includes(query)) return;
    const row = element('div',null,'packet');
    row.append(element('b',String(i+1).padStart(2,'0')+'  '+name),element('span',way),element('div',description));
    rows.push(row);
  });
  $('#count').textContent = rows.length+' of '+packets.length+' packets';
  $('#catalog').replaceChildren(...(rows.length?rows:[element('p','No matches. Try a different direction or search term.')]));
}
$('#direction').onchange = $('#query').oninput = filterPackets;
$('.tools').hidden = false;
filterPackets();
