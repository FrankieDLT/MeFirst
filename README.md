# MeFirst

A party buzzer for phones. Everyone opens the same page, and the first player to push the button wins.

Built with HTML, CSS, JavaScript and plain Java. There are no libraries, no database and no logins.

## Requirements

- A computer with JDK 21 or newer. Check with `java -version`.
- Phones with a current web browser.
- All devices on the same Wi-Fi network.

## Start the server

1. Open a terminal (PowerShell) in the project folder:

   ```
   cd path\to\MeFirst
   ```

2. Start the server:

   ```
   java Server.java
   ```

3. Wait for this message:

   ```
   MeFirst running on http://localhost:8080
   ```

4. Keep the terminal window open. Closing it stops the game.

Run the command from the project folder, because the server looks for the `public` folder there.

To stop the server, press `Ctrl+C`. To use another port, for example 9000, run `java Server.java 9000`.

## Connect guests

1. Find the computer's address:

   ```
   ipconfig
   ```

   Look for **IPv4 Address** under your Wi-Fi adapter. It usually looks like `192.168.x.x`.

2. Ask guests to join the same Wi-Fi as the computer.
3. Guests open this address in their browser, with your own IPv4 address:

   ```
   http://<IPv4-address>:8080
   ```

   Example: `http://192.168.1.20:8080`

Type `http://`, not `https://`. `localhost` works only on the computer that runs the server.

The router can give the computer a new address after a restart or reconnection, so check it on the day of the party. A QR code of the address makes joining faster.

## How to play

1. Each guest opens the page. The counter at the top shows how many players are connected.
2. Tap the page once before the round if you want sound. Phones block sound until the page is touched. Pushing the button also counts.
3. The first player to push the button wins. That phone turns blue, shows "Winner!" and plays a chime.
4. All other phones turn red.
5. A 10 second countdown starts with the first push. Other players can still push during it, and the page shows how many have pushed.
6. When the countdown ends, the round is locked.
7. The round resets by itself 60 seconds later, unless the host resets it sooner.

## Host (admin mode)

1. Tap **Admin mode** in the top right corner.
2. Enter the code `55551`.
3. The push button is replaced by **Reset count**, which starts a new round for everyone.
4. Tap **Exit admin mode** to play again.

- Only one host can exist. If someone else enters the code, the previous host is removed from admin mode.
- The host is not counted as a player.
- If the host's phone locks or loses connection, admin mode can end. Enter the code again.

**Note:** the code is shown in the admin dialog, so any guest can become host. To hide it, delete the line `<p class="hint">Password: 55551</p>` in `public/index.html` and reload the page.

## Troubleshooting

| Problem | What to do |
| --- | --- |
| A phone cannot open the page | Check that the server is running, the phone is on the same Wi-Fi (not mobile data) and the address is correct. |
| Still cannot open it | Allow Java through Windows Firewall on private networks (see below). |
| Guest Wi-Fi network | Many routers stop guest devices from reaching other devices. Use the main network. |
| Page stays on "Connecting…" | The server stopped or the connection dropped. Start the server again; open pages reconnect by themselves. |
| `Address already in use` | Another program, or an older server window, uses the port. Close it or use another port. |
| `Folder not found: ...public` | Run the command from the project folder. |
| No chime | Raise the media volume and tap the page once. On iPhone, turn off silent mode. |
| The game stops after a while | Prevent the computer from sleeping during the party. |

If Windows did not ask about the firewall, or the request was refused, run this once in PowerShell **as administrator**:

```
New-NetFirewallRule -DisplayName "MeFirst" -Direction Inbound -Protocol TCP -LocalPort 8080 -Action Allow -Profile Private
```

This works only if the Wi-Fi network is set to **Private** in Windows settings. If a rule that blocks Java already exists, remove it in Windows Defender Firewall, because blocking rules take priority.

## Put it on the internet (Render)

This gives a public `https://` link that works on any connection, including mobile data. Your computer does not need to be on.

GitHub Pages cannot be used, because it serves only static files and cannot run `Server.java`.

### Deploy

1. Make sure the code is in a GitHub repository.
2. Sign in at [render.com](https://render.com) with your GitHub account.
3. Choose **New**, then **Blueprint**.
4. Select the `MeFirst` repository and allow Render to access it.
5. Confirm the `mefirst` service from `render.yaml` on the **Free** plan, then apply.
6. Wait until the service shows **Live**. The first build takes a few minutes.
7. Copy the address shown by Render, such as `https://mefirst.onrender.com`, and share it with guests. Render adds extra characters if the name is taken.

If you prefer **New → Web Service**, select the repository, keep **Docker** as the language, choose the **Free** plan and deploy.

### Update the app

Commit your changes and push them:

```
git add -A
git commit -m "Describe the change"
git push
```

Render redeploys after a push to `main`. If it does not, choose **Manual Deploy** in the dashboard.

### Things to know

- The free service sleeps after about 15 minutes without visitors. The next visit takes about a minute, so open the link before the party starts. Check Render's current limits, because they can change.
- A restart, redeploy or sleep clears the current round.
- Run only one instance. Two instances would each keep a separate game.
- Everyone with the link joins the same game.
- The admin code is visible in the admin dialog, so anyone with the link can become host.

### Files used for deployment

| File | Purpose |
| --- | --- |
| `Dockerfile` | Compiles and runs the server. |
| `.dockerignore` | Keeps unneeded files out of the build. |
| `render.yaml` | Describes the Render service. |

The server uses the port given as an argument, then the `PORT` environment variable, then `8080`.

## How it works

### Files

| File | Purpose |
| --- | --- |
| `Server.java` | Serves the page and keeps the shared game state in memory. |
| `public/index.html` | Page structure and admin dialog. |
| `public/style.css` | Moving gradient background, layout and button colors. |
| `public/app.js` | Live updates, button actions and the chime. |

### Communication

Each page keeps one Server-Sent Events connection open, and the server pushes the new state to every page after each change. Actions are sent as `POST` requests. Every request carries a random `id` that is created on each page load and never stored on the device.

| Request | Body | Effect |
| --- | --- | --- |
| `GET /events?id=` | | Joins the session and receives live state. |
| `POST /press?id=` | | Pushes the button. |
| `POST /admin?id=` | code | Becomes the host. |
| `POST /admin/exit?id=` | | Leaves admin mode. |
| `POST /reset?id=` | code | Resets the round (current host only). |
| `POST /leave?id=` | | Leaves the session when the page closes. |

The server decides who was first: the winner is the first push that reaches it. A player on a slow connection can therefore lose to someone who tapped slightly later.

### Settings

These constants are at the top of `Server.java`. Restart the server after a change.

| Constant | Default | Meaning |
| --- | --- | --- |
| `ADMIN_CODE` | `55551` | Host code. Also update the text in `public/index.html`. |
| `COUNTDOWN_MS` | `10_000` | Countdown length in milliseconds. |
| `AUTO_RESET_MS` | `60_000` | Wait before the automatic reset. |
| `HEARTBEAT_MS` | `5_000` | How often the server checks for disconnected phones. |

The code field in `public/index.html` accepts up to 5 characters (`maxlength="5"`). Raise that value if you use a longer code.

## Privacy and security

Nothing is saved. Restarting the server clears everything. The connection is plain HTTP and the admin code is only a party-level lock, so use it on a network you trust.
