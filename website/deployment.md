# Operate the SpanCase documentation site

## Current state

The production address is `https://spancase.dev/`. On 2027-01-02 GitHub
[Pages settings](https://github.com/NjabuloM/spancase/settings/pages)
reported the custom domain as verified and its certificate as approved.
GitHub Actions is the publishing source and the `github-pages` environment
allows only the `main` branch.

**Launch is blocked.** The repository variable `DOCS_PAGES_ENABLED` is
`false` pending DOC-09 preflight. Pages currently reports
`http://spancase.dev/` with **Enforce HTTPS** off. The deployment check
requires HTTPS enforcement and an exact match with the production address.
Keep the switch off until both prerequisites pass.

**Last known good public deployment** — None yet.
The first successful deployment and live checks will establish the recovery
point. Record the commit, run and attempt, date, URL and smoke result here
after launch. For subsequent releases use the latest successful
[Documentation run](https://github.com/NjabuloM/spancase/actions/workflows/docs.yml)
with successful **deploy** and **smoke** jobs and no outstanding incident.
A build alone cannot establish a recovery point.

## First launch and subsequent deployments

1. Keep the [repository variable](https://github.com/NjabuloM/spancase/settings/variables/actions)
   off until the DOC-09 accessibility, mobile, browser and walkthrough preflight
   passes on the candidate. Rehearse recovery as described below. Check the
   [environment](https://github.com/NjabuloM/spancase/settings/environments)
   permits only the `main` branch, with no tag rules. In Pages settings,
   confirm GitHub Actions is selected. After approval, enable **Enforce HTTPS**
   and confirm the Pages API returns `https_enforced: true` and
   `html_url: https://spancase.dev/`. The [workflow](../.github/workflows/docs.yml)
   and [site configuration](.vitepress/discovery.mjs) must agree.
2. After approval, set the repository variable `DOCS_PAGES_ENABLED` to
   `true`. Changing the variable alone starts no build. Merge the reviewed
   launch PR into `main`. For later deployments merge a reviewed change
   through the same path. Never promote a PR artifact.
3. Follow the [workflow](../.github/workflows/docs.yml). The build checks the
   preview and both production paths, building the configured address last.
   Only successful upstream pushes to `main` upload that directory. The
   deploy job checks the current branch head, address, publishing source and
   HTTPS setting. It deploys the named artifact from the same run without
   checking out the repository or rebuilding. Only this job can write Pages
   and request an identity token. Pushes to `main` share a workflow concurrency
   group through the end of **smoke**. A newer push can replace a pending run
   but cannot interrupt the active run or deploy during its live checks.
   Pull requests run independently.
4. Compare the deployment summary's commit, run attempt and URL with
   [Pages history](https://github.com/NjabuloM/spancase/deployments/github-pages).
   The read-only **smoke** job runs [the browser checks](scripts/pages.mjs)
   with certificate validation on. It requires HTTP to redirect to the same
   HTTPS host and path, the correct revision and canonical links, working
   direct visits and reloads, and a 404 with a working link home. It checks
   for mixed content, HTTP errors and requests that failed before receiving
   a response. It ignores Chrome's cancellation of speculative prefetches
   during navigation. It allows three attempts for propagation. A smoke
   failure can leave a broken site live.
5. Complete the DOC-09 live checks for search, the demo and installation.
   After they pass, add the verified homepage and
   `guide/getting-started.html` links to the root README and update the
   repository About website and description. Keep the source instructions.

To repeat the live checks from `website/` with the [documented tools](README.md#install-and-edit),
check out the deployed commit and run the following in Bash.

```bash
npm ci
export DOCS_REVISION="$(git rev-parse HEAD)"
export DOCS_URL=https://spancase.dev/
export DOCS_LIVE_URL="$DOCS_URL"
npm run docs:live
```

## Preview recovery drill

Use a disposable checkout with the stable tag and Chrome installed. From
`website/`, use the production settings from [Search and sharing](README.md#search-and-sharing).
Run the following before the first deployment and after changing routing.
The temporary rename affects a generated preview file only.

```bash
set -eu
export DOCS_URL=https://spancase.dev/
export DOCS_PRODUCTION=true
export DOCS_REVISION="$(git rev-parse HEAD)"
npm run docs:build
npm run docs:check
npm run docs:pages
mv .vitepress/dist/guide/replay.html .vitepress/dist/guide/replay.saved
if npm run docs:pages; then
  echo 'Missing guide was accepted'
  exit 1
fi
mv .vitepress/dist/guide/replay.saved .vitepress/dist/guide/replay.html
npm run docs:pages
```

Check that the failing run identified a 404 for the replay guide. On
2027-01-02 the local project-path preview rejected the missing guide, then passed
after restoration. Direct visits and reloads of the homepage, quick start and
replay guide passed on both bases. An intentional missing URL returned 404
and the recovery link reached the correct homepage on each base. A mismatched
revision and an insecure live URL were also rejected. These were preview
tests. Public TLS and redirects still need live verification.

## Roll back the site

1. Set `DOCS_PAGES_ENABLED` to `false` to stop future deployments. Inspect
   queued and active runs separately. Allow an active Pages deployment to
   settle and check the actual public revision before acting. Disabling
   future deployments leaves the current site online.
2. Identify the last good public deployment above. Compare it with the
   failing SHA. Restore the affected documentation and configuration in a
   reviewed revert PR. Preserve unrelated changes, library tags and releases.
   If the first launch failed, fix forward from the rehearsed preview.
3. Repeat the preview checks, including recovery. After approval, re-enable
   deployment for the reviewed merge. Confirm the new SHA in the deployment
   summary and repeat all live checks. Never rerun an older build to replace
   a newer `main` commit.

## Custom domain and DNS recovery

Keep the [GitHub domain verification](https://docs.github.com/en/pages/configuring-a-custom-domain-for-your-github-pages-site/verifying-your-custom-domain-for-github-pages)
record and monitor registrar access, DNS and certificate renewal. Keep
registrar credentials and a copy of known good records and TTLs private.
Before launch, confirm the apex host resolves to Pages, check the certificate
and HTTP redirect, and verify the root path is canonical.

For a domain change, pause deployment and verify ownership of the replacement
host. Add it in Pages before directing traffic to it. Follow
[GitHub's DNS instructions](https://docs.github.com/en/pages/configuring-a-custom-domain-for-your-github-pages-site/managing-a-custom-domain-for-your-github-pages-site)
and avoid wildcards. Update the workflow's `DOCS_URL` and the local default
in a reviewed PR. Check both base paths and wait for DNS, certificate and
HTTPS enforcement checks before resuming.

To return to the project address, keep deployments paused. Restore the
saved web records or remove Pages targets and confirm propagation before
detaching the domain from Pages. Preserve unrelated DNS records. Restore
`https://njabulom.github.io/spancase/` as the production URL through review,
retain a separate root-path check and confirm the Pages address and HTTPS.
Redeploy and repeat the live checks. A Git revert alone cannot restore DNS.
