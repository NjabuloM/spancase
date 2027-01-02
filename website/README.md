# Work on the SpanCase documentation

The site uses VitePress. All commands below run in `website/`. Java builds run
independently from the repository root. The site needs no JDK, Maven build,
recordings, provider account or API key.

## Install and edit

Use a Git checkout with the stable release tag available locally. The build
reads the tag's file list with `git ls-tree`. If a shallow clone lacks the tag,
run `git fetch origin tag v0.1.0` for the current release. The build itself
does not fetch tags or contact GitHub.

Use Node.js 24 LTS and its bundled npm 11. CI reads the exact Node version
from [`.nvmrc`](.nvmrc). With nvm on Linux or macOS, run `nvm install` here.
On Windows, install the version in that file and use `npm.cmd` if PowerShell
blocks the npm script.

VitePress 1.6.4 requests Vite 5. The npm override pins Vite 6.4.6 to include
the [development server fix](https://github.com/advisories/GHSA-p4f5-76q4-ffq7).
Recheck the override when updating VitePress. Both servers bind to loopback.
Keep npm's optional dependencies enabled. The project uses platform binaries
from the lockfile and disables dependency installation scripts in `.npmrc`.

```sh
npm ci
npm run docs:dev
```

Open [the development server](http://127.0.0.1:5173/) or use the URL
printed in the terminal if the port is busy. Edit [the homepage](src/index.md),
[getting started](src/guide/getting-started.md) or an included guide such as
[offline replay](../docs/deterministic-replay.md). Check the live update.
Stop the server with Ctrl+C before building a production preview.

## Publish a guide

The [catalogue](.vitepress/catalog.mjs) is the allowlist and sidebar. Each
entry gives a label, a route without a leading slash or extension, and the
Markdown path from the repository root. Edit the original file in `docs/`
or the [customer example](../examples/customer-lookup/README.md). Keep
site-specific introductions in `website/src/`.

Both development and build commands recreate the ignored `.staging/` directory
from the listed files and the logo. Never edit that directory. Restart the dev
server after changing the catalogue. To add a page, review it against the
stable tag first, then add its row under the appropriate reader task. Keep
secrets, recordings, build outputs and local configuration out of the site.

- Write relative Markdown links for the original GitHub file. The renderer
  maps included destinations to site routes, retaining heading fragments.
  Other files and directories must exist at the stable tag. The build uses
  that Git tree to choose GitHub file and directory links. The preview checks
  those paths again, including links written as absolute URLs. **Page source**
  and the [maintainer checklist](../docs/releasing.md) follow `main` so readers
  can inspect the current documentation.
- Keep development instructions out of the stable build. A short, clearly
  labelled GitHub-only note can sit between `<!-- development-only -->`
  and `<!-- end-development-only -->` on separate lines outside code fences.
- The [architecture diagram](../docs/architecture.md) has one Mermaid source.
  GitHub renders it directly. The site converts its labelled nodes and arrows
  to a static diagram with a text description. If changing its flowchart
  syntax, update [the renderer](scripts/markdown.mjs) and inspect both views.

## Change the stable release

1. After publication, confirm the release tag, notes and supported versions.
   Set `stable` in [the catalogue](.vitepress/catalog.mjs) to the version without
   the leading `v`. This selects the release notes, badges and tagged source
   links. Update the tag in the setup instructions above and the literal
   versions in [getting started](src/guide/getting-started.md), including both
   clone commands, the installation link and both Maven dependencies. Readers
   can copy these directly from GitHub. Staging fails if they disagree with
   the catalogue.
2. Compare the mapped sources with the new tag. Confirm the root README,
   customer example, POM snippets and current notes describe the same release.
   Review commands, workflow paths, Java line links and fixture links against
   that tag. Recheck the [lookup demo](.vitepress/theme/LookupDemo.vue)
   against `CustomerScenario.java` and `CustomerWorkflowTest.java`, including
   the four source ranges. Preserve historical producer metadata and prior tags.
3. Run the walkthrough and the build checks below. Verify the homepage,
   release, source links and diagram. Check that development-only capabilities
   are omitted or clearly linked to separate development documentation.

## Build and preview

```sh
npm run docs:build
npm run docs:preview
```

The build writes static HTML and assets to `.vitepress/dist/`. Preview serves
the last build. Rebuild after edits or a change of base path. Keep the same
`DOCS_URL` for the build and preview. The [configuration](.vitepress/config.mjs)
defaults to the root of `https://spancase.dev/`.

| Base | Home | Nested guide | Local asset |
|---|---|---|---|
| Default | [/](http://127.0.0.1:4173/) | [Getting started](http://127.0.0.1:4173/guide/getting-started.html) | [Logo](http://127.0.0.1:4173/mark.svg) |
| Project path | [/spancase/](http://127.0.0.1:4173/spancase/) | [Getting started](http://127.0.0.1:4173/spancase/guide/getting-started.html) | [Logo](http://127.0.0.1:4173/spancase/mark.svg) |

To test the GitHub Pages project path, stop the server and run the commands for your shell.

**Linux or macOS**

```sh
DOCS_URL=https://njabulom.github.io/spancase/ npm run docs:build
DOCS_URL=https://njabulom.github.io/spancase/ npm run docs:preview
# After stopping the preview
DOCS_URL=https://njabulom.github.io/spancase/ npm run docs:check
```

**Windows PowerShell**

```powershell
$env:DOCS_URL = 'https://njabulom.github.io/spancase/'
npm.cmd run docs:build
npm.cmd run docs:preview
# After stopping the preview
npm.cmd run docs:check
Remove-Item Env:DOCS_URL
```

Open the guide directly and refresh it. Check the logo and the link back home.
Stop the preview and run `npm run docs:check` to repeat the automated CI checks
on port 4173. Use the same `DOCS_URL` as the build.
The check verifies that the answer passes, the `one-lookup` contract fails
and the explanation includes `TOO_MANY_CALLS`. It swaps the two badges in
an in-memory copy of the rendered homepage and checks that verification fails.
The generated files stay unchanged.

Run `npm run docs:demo` against the same build with Google Chrome installed.
The pinned Playwright driver uses the local browser, including on the Ubuntu
CI runner. The [browser check](scripts/demo.mjs) goes offline after loading
the homepage. It cycles through the four scenarios with the arrow keys,
checks focus, verdicts, announcements and source links, and rejects any
requests or navigation. It also opens the static example with scripting
disabled and follows **Run this example** to the guide.

The demo uses synthetic data. Its Java links point to the stable tag.
The correct lookup shows the replay of `v1` in `reviewPromptChange()`.
The revised prompt and incorrect ID show the comparison and subsequent
candidate rejection in that method. For the duplicate, the walkthrough's
one-line change demonstrates the answer assertion. The linked
`repeatedLookupFailsTheCountContract()` test checks the violation and its
zero-based sequence. That test passes when it finds the duplicate.

The check tests stale versions in the original guide and a file that exists
only in the local install. It then visits every mapped page and verifies its
release and source links.
It checks local destinations and heading fragments across the site. Each internal
destination must stay under the configured base and return HTTP 200.
Navigation and **Get started** must reach the local guide. The homepage
resources link directly to its adoption section. The check reads each step's
commands, Java edits and expected output from
its rendered code blocks. It also repeats the duplicate lookup in an in-memory
copy of the restore step and confirms that verification fails. It runs without
Maven or external services.

With JavaScript disabled, open the preview at 375 px and 1440 px. Confirm
both calls, the returned name, the two check results and the count rule are
readable. Follow **Get started** to the run commands and **View on GitHub**
to the repository. Confirm both shells' commands are visible in the guide.
Follow **Use SpanCase in your project** from the homepage resources without
using the navigation menu. Check the release, licence, Hashnode
article and supported scope links, including their destination headings.

To exercise dead-link detection, temporarily add `[Missing](./missing-guide.md)`
on its own line in `src/index.md`. The build must fail and identify the missing
page. Also try changing a linked heading in an included guide. The preview
check must reject the stale anchor. Restore the link and heading, then rebuild.

To test frontmatter links, change only the homepage hero's `Get started`
destination to `/guide/missing-hero`. Leave the navigation intact. Run
`npm run docs:build` and then `npm run docs:check`. The preview check should
report the unexpected destination. Restore the action and repeat both
commands before committing.

When changing the walkthrough, run the tagged example in a disposable clone.
Check that both tests pass, the one-line edit fails only `reviewPromptChange()`
and restoring the original line brings both back to green offline. Keep the
test summaries in the PR and leave the repository example unchanged.

## Search and sharing

Open search with the button, Ctrl+K, Command+K or `/`. Use the arrow keys to
choose a heading, Enter to follow it and Escape to dismiss the dialog.
VitePress loads a local index on first use. Queries stay in the browser.
Detailed previews are disabled to avoid fetching pages while typing.
Keep diagnostic codes in descriptive headings with a useful explanation
immediately below. The index reads the staged Markdown, including guides
maintained in the repository.

Run `npm run docs:search` with Chrome installed against the last build.
The [browser test](scripts/search.mjs) checks the empty state, switches
offline, checks the first three results for `replay`, `TOO_MANY_CALLS`,
`REPLAY_TOOL_MISMATCH` and `NOT_EVALUATED`, then reconnects to follow a
result. At 375 px it checks that Enter on **Close search** dismisses the dialog
and restores focus without navigating. Enter in the search field opens the selected result.

When upgrading VitePress, review the [home, menu and search template adjustments](.vitepress/search-accessibility.mjs)
for the dialog, labels and keyboard selection. The build reports the component,
pattern and match count if the upstream markup changes. Inspect that component
and remove any fixes VitePress now provides. Update the remaining patterns
and [template checks](scripts/search-accessibility.test.mjs), then repeat
the keyboard checks and inspect the accessibility tree with the dialog open.

The [publication settings](.vitepress/discovery.mjs) default to
`https://spancase.dev/` as the production address.
To change hosts, set `DOCS_URL` to the complete approved HTTPS site URL
including the trailing slash. Leave `DOCS_BASE` unset unless testing a path
override. Routing, canonical links, social previews and the sitemap share
the same prefix. Use the same settings for the build, preview and checks.

Preview builds include `noindex` and omit the sitemap. To rehearse the
production build locally, set the flag for the following commands in a
fresh shell. On PowerShell use `$env:DOCS_URL = 'https://spancase.dev/'`,
`$env:DOCS_PRODUCTION = 'true'` and `npm.cmd`.

```sh
export DOCS_URL=https://spancase.dev/
export DOCS_PRODUCTION=true
npm run docs:preflight
```

Close that shell before building another preview. Only production builds
generate `sitemap.xml` from the public catalogue. The error page always
has `noindex`. The checks parse the static HTML, compare every canonical
URL with the sitemap and load the [1200 × 630 social image](src/public/social.png)
from the local preview. They require no live domain or external service.
For site-owned Markdown, set `title` and `description` in front matter as
needed. Repository guides use their first heading and the description for
their route in the publication settings. Keep each description distinct.

The preflight builds the site and runs the static, demo, search, Pages and
[accessibility checks](scripts/accessibility.mjs). Use `npm run docs:accessibility`
to repeat just the last check. It runs Chrome and axe-core on the homepage
and demo, quick start, JUnit guide and contracts table at 320, 768 and 1440
CSS pixels in light and dark themes. Serious or critical findings fail the
build. Review other findings and compare the rendered pages with
[WCAG 2.2 AA](https://www.w3.org/TR/WCAG22/), including at 200% browser zoom.
Verify keyboard focus, labels, contrast, announcements, reduced motion and
horizontal scrolling. Only wide code or tables should need horizontal scrolling.

Full-page mobile and desktop screenshots are written to `audit/` outside
the site. The Documentation run retains the production preview screenshots
as a separate artifact for 14 days. See [the preflight record](preflight.md)
for scope and limitations.

## Manual launch checks

Keep `DOCS_PAGES_ENABLED=false` until both checks below have genuine,
anonymised observations and the preflight is approved. Run them on the same
reviewed commit. Use `npm run docs:preview` after production preflight.
Record only observations, platform versions and a commit SHA. Omit names,
account details, local paths and raw transcripts.

### Screen reader

- [ ] With a screen reader running, reach the homepage scenario group by
  keyboard. Select **Correct lookup**, then **Duplicate lookup**.
- [ ] Record what was actually spoken after the switch and where focus stayed.
  Check whether the listener can distinguish the answer result from the
  one-call rule, find the extra call and reach the guide.
- [ ] Repeat with reduced motion enabled. Record missing, repeated or
  misleading speech and any navigation difficulty.

```text
Commit / date / preview URL
OS / browser / screen reader and versions
Spoken result and focus after the switch
Extra call, rule and guide reachable
Reduced-motion observations
Outcome / blockers / fix and retest
```

### First-time reader

- [ ] Ask someone unfamiliar with SpanCase to follow **Get started** from
  a fresh directory, using the guide alone. Let them choose their shell.
- [ ] Observe the initial run, duplicate lookup and repair. Ask which check
  failed, why the other test passed and how a diff differs from a failed rule.
- [ ] Record any help needed. Revise unclear instructions and repeat the
  affected steps before signing off.

```text
Commit / date / preview URL
OS / shell / JDK / example tag
Observed test counts before, during and after the edit
Reader’s explanation of the failed rule, passing test and diff
Unclear steps / assistance given
Outcome / guide change and retest
```

## Use the theme

The [theme](.vitepress/theme/) extends VitePress. Use its navigation, fenced
code blocks and appearance switch. The first visit follows the system theme.
The switch saves the reader's preference. Keep commands free of shell prompts
so the built-in copy button produces runnable text.

Use the exact [contract status](../spancase-core/src/main/java/dev/spancase/core/contract/ContractResult.java)
in Markdown. `ContractResult` supplies the icon and label for `PASSED`,
`FAILED`, `SKIPPED` and `NOT_EVALUATED`. An unsupported value stops the build
and lists the permitted statuses. Use a separate `DiffLabel` for a
change relative to a baseline. A passing result can still have a change.

```md
<ContractResult status="PASSED" /> <DiffLabel>Prompt changed</DiffLabel>
```

When editing the [theme styles](.vitepress/theme/style.css), check the homepage
and guide in both modes at desktop and mobile widths. Tab to the links, theme
switch and copy buttons. Use the arrow keys to switch shell tabs. Paste the
examples into a plain-text editor and check the results in greyscale.

## Continuous integration

The [documentation workflow](../.github/workflows/docs.yml) runs on every pull
request and push to `main`. It installs from `package-lock.json`, checks an
unindexed preview, tests the GitHub Pages project path and builds the
production site at the custom domain root last. Only a successful push build
on `main` uploads `.vitepress/dist/` for Pages. Pull requests have read-only
repository access and skip Pages upload and deployment. CI checks out the
full history so the stable tag is available even on pull requests.

Run `npm run docs:pages` on a production preview with Chrome to check direct
visits, refreshes and 404 recovery. A separate preview page resets one
stylesheet connection and checks that the monitor identifies the failed URL.
This fault is never injected against the live site.
In CI, the production HTML carries the commit SHA so the same checks can
detect a stale deployment. No Pages configuration is needed for preview.

The [Pages operator guide](deployment.md) covers launch, verification,
rollback and domain changes. Leave `DOCS_PAGES_ENABLED` off until DOC-09
preflight passes. Only the deployment job requests Pages and identity token
write permissions. The live smoke check runs separately with read-only access.
Keep dependencies, `.staging/`, VitePress cache and build output out of Git.
