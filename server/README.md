# RatGW server

Takes the log from each site's gateway and shows it in plain words, from anywhere you can reach this computer. It runs on a Linux laptop now and moves to a rented server
later with no change to the code. It needs Python 3.9 or newer and `openssl`, which Linux already has. Nothing else to install.

People can only look. It can't change a setting on any board. An AI can only switch something if you turn that on at the site, for outputs you picked there.

## Start it

```
python3 server/start.py
```

The first time, it shows three things:

1. **Your login.** Write the password down: it isn't shown again. (Forgot it? `python3 server/start.py --new-password`)
2. **The address** to open in a browser, like `https://192.168.1.20:8443`.
3. **Its fingerprint.** The app shows the same one when you connect a gateway.

The browser warns you the first time. That's because the server made its own certificate. Choose to go on.

Ctrl+C stops it. Everything is kept in one file, `server/data/ratgw.db`. Copy that file while the server is stopped to back it up, and keep it private.

## Try it with the pretend gateway

1. In the browser, open **Set up**, type a site name and tap **Add a gateway**. Copy the address and the key.
2. In a second terminal:

```
python3 server/pretend-gateway --address https://192.168.1.20:8443 --key gw_the_key_it_gave_you
```

3. It shows the server's fingerprint. If it matches, type `yes`.

Boards, presses, an alarm and a dropout start to show up on the page. You can type `open`, `lights`, `alarm`, `drop`, `back` and `quit`.

## Let an AI ask about a site

It can ask what's on, what's open, which boards aren't answering, any faults, and what happened lately. It always says how old that is. It works with the pretend gateway too.

1. **Set up**, *AI assistants*: pick the site, give the AI a name, tap **Add a login for an AI**.
2. For Claude Code on the same laptop, copy the whole `claude mcp add ...` line it shows into a terminal. Then start `claude` and ask *"What's on at the workshop?"*
3. For another AI app on the laptop that takes an MCP command, use the second line it shows.

Each AI has its own login, for one site only. **Cancel** on the same page stops it at once. An AI in the cloud can't reach a laptop: that needs the rented server, where it uses
`https://your-address/mcp` with the key as a bearer token.

## Let an AI switch something

Off unless you turn it on. **Try it with the pretend gateway first, then on a bench light only.** A real gate waits until the real gateway board has been tested.

The rules, all checked by the gateway itself, so a hacked server or a fooled AI can't get round them:

- Only outputs on the gateway's own list, picked in the app at the site.
- Lights can switch straight away. **Gates, doors and locks need a yes on your phone each time**, with your fingerprint or screen lock. No answer in 60 seconds means no.
- Old, repeated or unsigned requests are refused, and nothing waits to run after a dropout.
- "Done" is only said when the board itself confirms it. Every try is in the log with who asked.
- Never on vehicles, and never starters, hold-to-run outputs, flashers or alarms.

With the pretend gateway:

1. Stop it and start it again with `--control` at the end. This terminal is now the owner's phone too.
2. **Set up**, *AI assistants*: add a login with the *It may also ask the gateway to switch* box ticked, and use that one's command.
3. Ask the AI to switch the workshop lights on. It does.
4. Ask it to open the gate. The terminal asks you: type `yes` or `no`.
5. Ask it to switch the fan on. It's refused, because the fan isn't on the site's list.

With the real one, in the app: the gateway's page, **Control by AI** (pick the outputs, set up your phone, turn it on), then on the TX: **Board**, **Control by AI**, **Allow it**. The question
shows while the Ratcomms app is open and can reach the server.

## Connect the real gateway

In the app, on the gateway's page: **Where the log goes**, **Add your server**. Type the address and the key, and check the fingerprint.

The gateway and the laptop have to be on the same network. **Don't open the laptop to the internet** (no port forwarding). To look at sites from elsewhere, move the server to a
rented one first.

If the laptop has a firewall, let the port in: `sudo ufw allow from 192.168.0.0/16 to any port 8443 proto tcp`.

## Move it to a rented server later

1. Copy this folder and `ratgw.db` across.
2. Point a web address at the server, like `logs.example.com`.
3. Get a free certificate: `sudo certbot certonly --standalone -d logs.example.com`
4. Start it with that address:

```
python3 server/start.py --port 443 --web-address logs.example.com \
  --cert /etc/letsencrypt/live/logs.example.com/fullchain.pem --key /etc/letsencrypt/live/logs.example.com/privkey.pem
```

A renewed certificate is picked up by itself. In the app, add the new address on each gateway with the same key. No fingerprint question this time.

To keep it running after a restart, save this as `/etc/systemd/system/ratgw.service` (with your own paths and name), then `sudo systemctl enable --now ratgw`:

```
[Unit]
Description=RatGW server
After=network-online.target
[Service]
User=ratgw
ExecStart=/usr/bin/python3 /home/ratgw/server/start.py
Restart=always
AmbientCapabilities=CAP_NET_BIND_SERVICE
[Install]
WantedBy=multi-user.target
```

## Good to know

- **A gateway that goes quiet** for 5 minutes becomes the biggest thing on the page. Every page says how old its information is.
- **Logs** are kept 90 days, and can be saved as CSV or JSON from each site's page.
- **Letting a client look:** Set up, *Let someone look at one site*. They see that site only, and can't set anything up.
- **A key got out?** Set up, *Make a new key*. The old one stops working at once.
- **Alarm messages (SIA DC-09, Contact ID)** come in on port 8444, encrypted only. Set up, *Alarm account*, gives the account number and key. `--alarm-port 0` turns it off.

## GitHub instead of a server

The gateway can also keep the log in a private GitHub repository, at most once every 15 minutes. That needs no server. See **How do I get a key?** in the app.

As an extra, this Action (saved as `.github/workflows/alarm.yml` in that repository) opens an issue when an alarm shows up in the log, and the GitHub app on your phone tells you. It can be
15 minutes late or more, so never rely on it for something someone must act on.

```yaml
on: { push: { paths: ['logs/**.txt'] } }
permissions: { contents: read, issues: write }
jobs:
  alarm:
    runs-on: ubuntu-latest
    steps:
      - uses: actions/checkout@v4
        with: { fetch-depth: 2 }
      - env: { GH_TOKEN: '${{ github.token }}' }
        run: |
          git diff HEAD^ HEAD -- 'logs/**.txt' | grep '^+.*ALARM: ' | cut -c2- > new.txt || exit 0
          gh issue create --title "Alarm in the site log" --body-file new.txt
```

## For whoever works on it

- `ratgw/web.py` pages and the gateway's connection, `db.py` the data file, `dc09.py` the alarm receiver, `pretend.py` the pretend gateway.
- Everything a gateway sends is treated as untrusted: size limits, plain text only, and it can only write to its own site.
- `control.py` passes on what an AI asks to have switched. It decides nothing: the gateway does (`firmware/src/gwctl.cpp`).
- `mcp.py` is the AI side, and `ratgw-mcp` the small program an AI app on the same computer runs.
- Tests: `python3 server/tests/test_server.py`, `test_mcp.py`, `test_control.py`, and `python3 server/tests/test_gateway.py`, which builds the gateway's real sending code for this computer.
