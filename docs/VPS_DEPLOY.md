# Deploy the API to an Ubuntu VPS

GitHub Actions builds and tests the backend, then a manual run publishes it on a GitHub runner and copies only the published files to the VPS. The Android app is built separately and is never installed on the VPS. The server needs the ASP.NET Core 10 runtime, PostgreSQL 16 or newer, Nginx, SSH, and rsync; it does not need Git or the .NET SDK.

## Prepare the VPS once

Run these commands as a sudo-capable administrator. Use the package instructions for your Ubuntu version if `postgresql-16` or `aspnetcore-runtime-10.0` is not in its configured repositories.

```bash
sudo apt update
sudo apt install -y aspnetcore-runtime-10.0 postgresql-19 nginx rsync curl
sudo systemctl enable --now postgresql nginx
sudo adduser --disabled-password --gecos '' distribution
sudo install -d -o distribution -g distribution -m 700 /opt/distribution /opt/distribution/releases
sudo -u postgres createuser --login distribution_app
sudo -u postgres createdb --owner=distribution_app distribution
sudo -u postgres psql -c '\password distribution_app'
```

Create `/opt/distribution/api.env`, set its owner to `distribution:distribution` and mode to `600`, then edit it with the private values below. Keep it out of the repository and outside `releases/`. Its values must be valid shell assignments so the one-time migration command can load them; quote the connection string because it contains semicolons.

```bash
ConnectionStrings__Distribution='Host=127.0.0.1;Port=5432;Database=distribution;Username=distribution_app;Password=YOUR_DATABASE_PASSWORD'
Jwt__Issuer='distribution-production'
Jwt__Audience='distribution-mobile'
Jwt__SigningKey='YOUR_RANDOM_KEY_OF_AT_LEAST_32_BYTES'
SEED_MANAGER_USERNAME='manager'
SEED_MANAGER_PASSWORD='YOUR_PRIVATE_MANAGER_PASSWORD'
```

Generate a signing key with `openssl rand -base64 48`. The manager password must have at least eight characters including uppercase, lowercase, a digit, and a symbol. After the first successful seed, remove both `SEED_MANAGER_USERNAME` and `SEED_MANAGER_PASSWORD` from the file; future deployments will leave the existing account intact. Keep the JWT key stable across deployments or all existing tokens will become invalid.

Create `/etc/systemd/system/distribution-api.service`:

```ini
[Unit]
Description=Distribution API
After=network.target postgresql.service

[Service]
User=distribution
Group=distribution
WorkingDirectory=/opt/distribution/current
EnvironmentFile=/opt/distribution/api.env
Environment=ASPNETCORE_ENVIRONMENT=Production
Environment=ASPNETCORE_URLS=http://127.0.0.1:5080
ExecStart=/usr/bin/dotnet /opt/distribution/current/Distribution.Api.dll
Restart=always
RestartSec=5

[Install]
WantedBy=multi-user.target
```

Run `sudo systemctl daemon-reload` and `sudo systemctl enable distribution-api.service`. The first deployment starts it. Allow the `distribution` user to restart only this service by running `sudo visudo -f /etc/sudoers.d/distribution-deploy` and entering:

```text
distribution ALL=(root) NOPASSWD: /usr/bin/systemctl restart distribution-api.service
```

Create `/etc/nginx/sites-available/distribution-api` and enable it. Keep port 5080 and PostgreSQL port 5432 closed to the public internet; allow SSH and HTTP in the VPS firewall.

```nginx
server {
    listen 80;
    server_name _;
    client_max_body_size 6m;
    location / {
        proxy_pass http://127.0.0.1:5080;
        proxy_set_header Host $host;
        proxy_set_header X-Real-IP $remote_addr;
        proxy_set_header X-Forwarded-For $proxy_add_x_forwarded_for;
        proxy_set_header X-Forwarded-Proto $scheme;
    }
}
```

Enable the site on the **VPS**. These commands remove the stock Nginx site if it is enabled, so requests to the VPS IP reach this API:

```bash
if [ ! -L /etc/nginx/sites-enabled/distribution-api ]; then sudo ln -s /etc/nginx/sites-available/distribution-api /etc/nginx/sites-enabled/distribution-api; fi
if [ -L /etc/nginx/sites-enabled/default ]; then sudo unlink /etc/nginx/sites-enabled/default; fi
sudo nginx -t
sudo systemctl reload nginx
```

In the Hostinger VPS firewall, allow your SSH port and TCP port 80. Keep ports 5080 and 5432 closed to the internet. If you use UFW on the VPS with the default SSH port, these commands add the corresponding rules; check the rules before enabling UFW:

```bash
sudo ufw allow 22/tcp
sudo ufw allow 80/tcp
sudo ufw status
```

## Enable multiple dispatch points

1. Deploy the API and run its database migration before distributing the Android update. Leave `Dispatch__MultiPointEnabled` unset or `false` during the upgrade. The migration copies the old location into both **Factory** and **Legacy Dispatch Point**, puts existing active clusters under the legacy point, and preserves the origin for existing assigned deliveries. If there was no saved location, set the Factory location and assign clusters during setup.
2. Update the Android app on manager and driver phones. Verify that an existing delivery still shows the expected pickup and that store navigation works.
3. Add `Dispatch__MultiPointEnabled=true` to `/opt/distribution/api.env` and restart `distribution-api.service`. In the app, open **Factory and Dispatch Points**, add the points, and use **Assign clusters** to move clusters to their new points. Review any existing drafts affected by those moves before assigning them.
4. Check **My Deliveries** for two allocations from different points. Each must show its own pickup location. Keep the flag enabled once multiple points are in use; turning it off would return older clients to a single legacy origin. Use a forward fix for any database changes after cutover.

## Create a deployment SSH key

The following commands are for **Windows PowerShell on your PC**. Replace the example IP, then run the block. `ssh-keygen` asks for a passphrase; press Enter twice for an empty passphrase so GitHub Actions can use this dedicated key without a prompt.

```powershell
$vpsIp = 'YOUR_VPS_IP'
$deployKey = Join-Path $env:USERPROFILE '.ssh\distribution_vps_deploy'
New-Item -ItemType Directory -Force (Split-Path $deployKey) | Out-Null
ssh-keygen -t ed25519 -f $deployKey -C 'distribution-vps-deploy'
Get-Content "$deployKey.pub" | ssh "root@$vpsIp" 'install -d -o distribution -g distribution -m 700 /home/distribution/.ssh && cat >> /home/distribution/.ssh/authorized_keys && chown distribution:distribution /home/distribution/.ssh/authorized_keys && chmod 600 /home/distribution/.ssh/authorized_keys'
ssh -i $deployKey "distribution@$vpsIp" 'whoami'
```

The last command should print `distribution`. If root SSH login is disabled, use Hostinger's browser terminal to create `/home/distribution/.ssh/authorized_keys` and paste the contents of `$deployKey.pub`, then set its owner and permissions as shown above.

## Add the GitHub Actions secrets

Use the Hostinger browser terminal to get the server's Ed25519 host-key fingerprint with `sudo ssh-keygen -lf /etc/ssh/ssh_host_ed25519_key.pub`. Compare it with the fingerprint shown when your PC first connects over SSH. The `VPS_HOST_KEY` secret needs the **full public key**, not just that fingerprint.

On your PC, install and authenticate [GitHub CLI](https://cli.github.com/) with `gh auth login` if needed. From the repository root in **PowerShell**, run this block after setting `$vpsIp` and `$deployKey` above:

```powershell
$hostPublicKey = (ssh "root@$vpsIp" 'cat /etc/ssh/ssh_host_ed25519_key.pub').Trim()
$keyParts = $hostPublicKey -split '\s+'
$knownHostLine = "$vpsIp $($keyParts[0]) $($keyParts[1])"
gh secret set VPS_HOST --body $vpsIp
gh secret set VPS_USER --body 'distribution'
Get-Content -Raw $deployKey | gh secret set VPS_DEPLOY_KEY
$knownHostLine | gh secret set VPS_HOST_KEY
gh secret list
```

The list should contain `VPS_HOST`, `VPS_USER`, `VPS_DEPLOY_KEY`, and `VPS_HOST_KEY`. If you do not use GitHub CLI, add the same four repository secrets under **GitHub repository → Settings → Secrets and variables → Actions → New repository secret**. Keep the private key on your PC and in the GitHub secret only; never commit it.

## Deploy and check

Commit the deployment changes and push `main` before triggering deployment; GitHub Actions can only deploy code already on GitHub. From the repository root in PowerShell, review and commit the deployment files if you have not committed them already:

```powershell
git status --short
git add .github/workflows/ci.yml backend/Distribution.Api/Program.cs scripts/deploy-vps.sh docs/VPS_DEPLOY.md README.md
git diff --cached
git commit -m "Add VPS deployment workflow"
```

Then push and trigger the manual workflow:

```powershell
git push origin main
gh workflow run ci.yml --ref main
gh run list --workflow ci.yml --limit 3
```

The manual CI run first tests the backend, then publishes on the runner, copies the release to `/opt/distribution/releases/<commit SHA>`, runs migrations and seed, switches `/opt/distribution/current`, restarts the service, and checks `/health/ready`. Watch the new run under **GitHub → Actions → CI**. A failed migration leaves the running application release unchanged. A failed restart or health check restores the previous application release; database migrations are not automatically rolled back.

For a support reference with 32 hexadecimal characters, search the API journal by request ID with `sudo journalctl -u distribution-api.service --no-pager | rg -F '<request-id>'`. If the reference is a hyphenated UUID, look it up in `client_diagnostics.id` using an authorized database account. The corresponding `request_id` can link a diagnostic to a server log when the original request reached the API. Reports recorded during a full outage arrive after the phone reconnects to the API.

After the run succeeds, check the API from your PC:

```powershell
Invoke-RestMethod "http://$vpsIp/health"
```

It should show `status: ok`. If deployment fails, inspect the service on the VPS:

```bash
sudo systemctl status distribution-api.service --no-pager
sudo journalctl -u distribution-api.service -n 100 --no-pager
curl -fsS http://127.0.0.1:5080/health
```

The IP is for initial testing. For an Android release build, first add a DNS `A` record for a domain such as `api.example.com` pointing to the VPS IP. After DNS resolves, run the following on the VPS, replacing `api.example.com` with your domain:

```bash
sudo sed -i 's/server_name _;/server_name api.example.com;/' /etc/nginx/sites-available/distribution-api
sudo nginx -t && sudo systemctl reload nginx
sudo apt install -y certbot python3-certbot-nginx
sudo certbot --nginx -d api.example.com
sudo ufw allow 443/tcp  # only if you use UFW
curl -fsS https://api.example.com/health
```

Build Android on your PC with the HTTPS URL; replace `api.example.com` with the same domain:

```powershell
Push-Location mobile
.\gradlew.bat assembleRelease -PapiBaseUrl=https://api.example.com/
Pop-Location
```
