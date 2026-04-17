# OpenClaw: Android Self-Hosted AI Agent
## Architecture, Tradeoffs & Deployment Guide

---

## 1. TERMUX SETUP — HOW IT ALL FITS

```
Device Boot
    │
    ▼
Termux:Boot App ──triggers──▶ ~/.termux/boot/openclaw-boot.sh
                                    │
                                    ├── termux-wake-lock (acquire CPU lock)
                                    ├── sleep 8 (wait for system settle)
                                    └── start-agent.sh (watchdog)
                                              │
                                    ┌─────────▼──────────┐
                                    │  WATCHDOG LOOP      │
                                    │  - starts node      │
                                    │  - monitors exit    │
                                    │  - exponential      │
                                    │    backoff restart  │
                                    └─────────────────────┘
                                              │
                                    ┌─────────▼──────────────────────┐
                                    │  node index.js                 │
                                    │  NODE_OPTIONS:                 │
                                    │    --max-old-space-size=256    │
                                    │    --optimize-for-size         │
                                    │    --gc-interval=100           │
                                    │                                │
                                    │  Binds: 127.0.0.1:3000 only   │
                                    └────────────────────────────────┘
```

---

## 2. RAM OPTIMIZATION — DECISIONS & RATIONALE

### Why 256MB heap cap?
On a 4GB device, Android keeps ~1.5-2GB for system + apps.
Termux itself uses ~40-80MB. Setting `--max-old-space-size=256`
tells V8 to start GC early rather than expand heap. Without this,
V8 defaults to ~1.5GB limit and Android OOM-kills the process.

### Key flags explained:
| Flag                          | Effect                                      |
|-------------------------------|---------------------------------------------|
| `--max-old-space-size=256`    | V8 heap cap: triggers GC before OOM         |
| `--optimize-for-size`         | Prefers smaller code over speed             |
| `--gc-interval=100`           | GC every ~100 allocations (more frequent)   |
| `UV_THREADPOOL_SIZE=2`        | libuv threads: 4 is default, 2 saves RAM    |
| `npm install --omit=dev`      | Skip devDependencies entirely               |
| `--ignore-scripts`            | Skip postinstall scripts (faster + safer)   |

### Why NOT pm2?
pm2 itself consumes ~50-80MB RSS. On a constrained device, that's
significant. The bash watchdog loop costs ~1MB. Only add pm2 if you
need: cluster mode, advanced metrics, or multi-process management.
For a single agent process, the watchdog is strictly better.

---

## 3. PERSISTENCE STRATEGIES — TRADEOFFS

### Option A: Termux:Boot (RECOMMENDED)
```
Pros:  - Official Termux mechanism
       - Runs before user unlocks
       - Free app from F-Droid
Cons:  - User must install separate Termux:Boot app
       - Doesn't survive Termux uninstall
```

### Option B: Wake Lock Only
```bash
termux-wake-lock   # Prevents CPU sleep indefinitely
```
```
Pros:  - Simple, no extra app
       - Keeps process alive during screen-off
Cons:  - Won't survive reboot
       - Requires Termux:API package
       - Battery drain is real (~5-10% extra/day)
```

### Option C: Android Background Battery Exemption
Instruct users to:
Settings → Battery → OpenClaw → Unrestricted
```
Pros:  - System-level, most reliable
       - Works even without wake lock
Cons:  - Manual user action
       - UI varies across OEM skins (Samsung, MIUI, etc.)
```

### Option D: Combination (BEST for production)
termux-wake-lock + Termux:Boot + battery exemption instructions
This covers: CPU sleep, reboot recovery, aggressive OEM killers.

---

## 4. SECURITY MODEL

### Network exposure:
```
                    ┌─────────────────────┐
External Internet ──│  NOT REACHABLE      │
                    └─────────────────────┘
                              ✗
                    ┌─────────────────────┐
Same WiFi Network ──│  NOT REACHABLE      │  ← bind to 127.0.0.1
                    └─────────────────────┘
                              ✗
                    ┌─────────────────────┐
Localhost only     ──│  :3000 REACHABLE    │  ← only Termux processes
                    └─────────────────────┘
                              ✓
```

To expose to LAN (development only):
Change HOST=0.0.0.0 in .env + use a reverse proxy with auth.
Never expose directly to internet without TLS + auth layer.

### .env permissions:
```bash
chmod 600 ~/.openclaw/.env   # Owner read/write only
```
This ensures other Termux sessions (if any) can't read your API keys.

### API keys — better approach:
Instead of storing keys in .env plaintext, use:
```bash
# Store encrypted with Termux's keystore
termux-keystore put OPENAI_KEY "sk-..."
# Read at runtime:
export OPENAI_API_KEY=$(termux-keystore get OPENAI_KEY)
```

---

## 5. APK ARCHITECTURE — DEEP DIVE

```
OpenClaw APK
├── app/src/main/
│   ├── java/com/openclaw/agent/
│   │   ├── MainActivity.kt      ← UI: buttons + WebView
│   │   ├── AgentService.kt      ← Foreground service: runs node process
│   │   ├── NodeInstaller.kt     ← Extracts assets to filesDir
│   │   ├── BootReceiver.kt      ← Restart on device reboot
│   │   └── OpenClawApp.kt       ← Application class init
│   ├── assets/
│   │   ├── node/bin/node        ← ARM64 Node.js binary (~18MB stripped)
│   │   ├── openclaw/            ← Agent JS code + node_modules
│   │   └── manifest.sha256      ← Idempotency hash
│   └── res/
│       └── layout/activity_main.xml
└── build.gradle.kts
```

### Node.js Binary Sources (pick one):

**Option 1: nodejs-mobile-android (BEST)**
```
Repo: https://github.com/nodejs-mobile/nodejs-mobile
License: Apache 2.0
Size: ~18MB ARM64 stripped
Integration: JNI bridge available, or shell exec
```

**Option 2: Build your own from source**
```bash
# Cross-compile on Linux host:
cd node/
./configure --cross-compiling \
  --dest-cpu=arm64 \
  --dest-os=android \
  --openssl-no-asm \
  --without-inspector \   # saves ~8MB
  --without-npm \         # saves ~5MB
  --without-node-snapshot
make -j$(nproc)
```

**Option 3: termux-packages pre-built**
Extract nodejs binary from Termux .deb:
```bash
apt download nodejs
dpkg -x nodejs*.deb ./
# Copy ./data/data/com.termux/files/usr/bin/node
```

### WebView Security:
```kotlin
// In initWebView():
webView.settings.apply {
    allowFileAccess = false           // Block file:// URLs
    allowContentAccess = false        // Block content:// URLs
    javaScriptEnabled = true          // Needed for dashboard
    // NO setAllowUniversalAccessFromFileURLs (default false = good)
}
// Only load localhost — never external URLs in this WebView
webView.loadUrl("http://127.0.0.1:3000")
```

### API Key Storage in APK:
```kotlin
// Use EncryptedSharedPreferences (backed by Android Keystore)
val prefs = EncryptedSharedPreferences.create(
    context,
    "openclaw_secure",
    MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(),
    EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
    EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
)
prefs.edit().putString("openai_key", apiKey).apply()
// Keys are hardware-backed on devices with StrongBox
```

---

## 6. ONE-LINE INSTALLER

```bash
curl -fsSL https://raw.githubusercontent.com/your-org/openclaw/main/install.sh | bash
```

For verified installs (recommended):
```bash
curl -fsSL https://your-domain/install.sh -o /tmp/oc_install.sh && \
  echo "EXPECTED_SHA256  /tmp/oc_install.sh" | sha256sum -c && \
  bash /tmp/oc_install.sh
```

---

## 7. KNOWN ANDROID OEM ISSUES

| OEM          | Issue                                | Fix                                      |
|--------------|--------------------------------------|------------------------------------------|
| Samsung      | Adaptive Battery kills Termux        | Battery → Unrestricted + add to allowed  |
| MIUI/Xiaomi  | MIUI Autostart disabled by default   | Security App → Autostart → Enable Termux |
| OnePlus      | Background app optimization          | Battery → Battery Optimization → Exempt  |
| Huawei       | EMUI power-intensive apps list       | Phone Manager → Protected Apps          |
| Stock Android| Doze mode after screen-off           | wake-lock handles this                   |

---

## 8. QUICK REFERENCE

```bash
# Check if agent is running
pgrep -f "node.*index.js" && echo "RUNNING" || echo "STOPPED"

# View logs (last 50 lines)
tail -50 ~/.openclaw.log

# Restart agent
pkill -f "node.*index.js"; bash ~/openclaw/start-agent.sh &

# Check RAM usage
ps aux | grep node | awk '{print $6}' | awk '{sum+=$1} END {print sum/1024 " MB"}'

# Kill watchdog + agent
pkill -f "start-agent.sh"; pkill -f "node.*openclaw"
```
