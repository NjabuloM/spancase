# DOC-09 preflight record

## 2027-01-02 production preview

**Launch pending.** The [screen-reader and first-time reader checks](README.md#manual-launch-checks)
are open. No human observations have been recorded. Keep `DOCS_PAGES_ENABLED=false`.
The target is `https://spancase.dev/`. All browser results below are from
local builds. Public smoke verification is pending the first deployment.

The DOC-09 changes were tested on Windows against a checkout based on
`bde7d7cd7de9b27cb3ad48b26e9472ab3d09dc1a`. Each
[Documentation run](https://github.com/NjabuloM/spancase/actions/workflows/docs.yml)
records its tested SHA and publishes the four production preview screenshots
in the corresponding `docs-screenshots` artifact. The PR build tests a merge
commit. Repeat the preflight on the launch candidate.

| Check | Observations |
| --- | --- |
| Local tooling | Node 24.24.0, npm 11.21.3, Chrome 159.0.8154.113 and axe-core 4.14.1 |
| Routes and assets | 20 pages and 27 distinct local assets checked on each base. Internal links, fragments, release links, canonical URLs, sitemap and image checks passed. |
| Layout and contrast | 24 page, width and theme combinations per base passed with no serious or critical axe violations. The homepage includes the demo. The other pages were Getting started, JUnit 5 scenarios and Write contracts. |
| Keyboard and motion | With reduced motion, exercised search, mobile navigation, theme switching, scenario selection, skip link, copy and next page. Checked focus return and the live status text. |
| Zoom | A disposable Chrome profile used 200% browser zoom in a 1440 px window. Chrome reported a 711 × 452 CSS viewport at device pixel ratio 2. All four pages passed in both themes. The keyboard journey passed at this zoom. |
| Recovery | Nested page reloads, the 404 link home, script-free example, offline demo and local search passed on both bases. |
| External links | Checked separately. The tagged release, workflow test, scenario source, licence and article returned HTTP 200. The local installation link reached the release heading. |

The first scan identified a missing main landmark on the homepage and
unlabelled page metadata outside the guide landmarks. The mobile navigation
also allowed focus to move behind the open menu. The revised templates add
the landmarks and close the menu on Escape or when keyboard focus leaves it.

In the temporary checkout, each of the following isolated changes made a
check fail. The original HTML was restored after each run.

- An unknown route and a missing fragment failed the internal link checks.
- A missing `rel="preload stylesheet"` resource failed the asset check.
- Replacing the duplicate-call failure badge with a pass failed the demo check.
- An unnamed button on the JUnit guide failed the axe `button-name` check.

## Independent example run

Using the [quick start](src/guide/getting-started.md), a fresh clone of
`v0.1.0` at `15210f64a34dd0b1bc45affab37edde1e80d55ee` ran two tests
successfully. Repeating the lookup offline produced one failure in
`reviewPromptChange()` at the `one-lookup` assertion. Restoring the original
line returned both tests to green offline. The guide now explicitly contrasts
the prompt diff with the duplicate-call violation.

This was an automated reproduction. Browser checks cannot establish what a
screen reader actually announced or whether a new reader understood the
example. Coverage is limited to the tested Chrome configurations and
representative pages. Use the two blank evidence templates in the
[manual checklist](README.md#manual-launch-checks) before approving launch.

## After launch

Record the public URL, full deployed SHA, run link, date, results for HTTPS,
navigation, search, demo and installation, and any outstanding issues in the
[operator record](deployment.md#current-state). Keep the previous recovery
point until all checks pass.
