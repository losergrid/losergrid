# losergrid-ui

The Losergrid Admin Portal (Phase 6). It is a single-page app that uses only Losergrid's public
REST API, the same API any Usergrid client uses. With it you can manage organizations, apps,
users, groups, roles and data, run `ql` queries, and start a re-index.

Status: built. Every page in the table below works except Register.

The API serves the portal at **http://localhost:8080/portal**. Quarkus Quinoa builds it during
the Maven build (`npm ci`, `npm test`, `npm run build`), so building `losergrid-api` needs Node.

## Develop

Needs Node 24 and npm 11.

The easiest way is dev mode from the repo root: `./mvnw -pl losergrid-api -am quarkus:dev`
starts the API and Vite together, with live reload for both, at http://localhost:8080/portal.
Dev mode creates the admin `superuser` / `superuser`.

To run Vite on its own against an API already on :8080:

```sh
npm install
npm run dev      # http://localhost:5173/portal/
npm test         # Vitest
npm run lint     # ESLint
npm run format   # Prettier
npm run build    # tsc -b && vite build, output in dist/
```

The app is served under `/portal/`. In dev, Vite proxies every request whose path does not start
with `/portal` to `http://localhost:8080` (`/management/**`, `/status`, `/q/**`, `/{org}/{app}/**`),
so the browser sees one origin. Dev login: `superuser` / `superuser`.

## End-to-end tests

Playwright (Chromium only) tests the portal in a browser: login, org and app, Data, Roles, Users and
Groups, Shell and a deep link. They are in `e2e/` and run against a server that is already up, at
`E2E_BASE_URL` (default `http://localhost:8080`). Start the stack first (`docker compose up -d --build`
from the repo root, or the dev server). Then, once per machine, `npx playwright install chromium`, and
run `npm run e2e`. Global setup logs in as `E2E_USER` / `E2E_PASSWORD` (default `superuser` /
`superuser`), creates a new org with an admin and an app with a random suffix, and writes them to
`e2e/.run/run.json` (git-ignored). Each spec logs in as that org admin. Specs stay out of Vitest
(`vite.config.ts` excludes `e2e/**`). `npm run e2e:typecheck` checks them with `tsconfig.e2e.json`;
the app build does not include them. Reports and traces go to `playwright-report/` and `test-results/`.

## Code layout

| Path | Contents |
|---|---|
| `src/api/` | `client.ts` (`apiFetch`, `ApiError`: bearer token, Usergrid errors, one refresh on `expired_token`), `auth.ts` (login, logout, token storage, session restore), `types.ts`, `management.ts`, `entities.ts` (`entityApi`), `hooks.ts` (`useMe`, `useApps`) |
| `src/components/` | Shared components: `DataTable`, `JsonEditor`, `ConfirmDialog`, `ErrorAlert`, `CopyButton`, `EmptyState`, `PageHeader`, `PageTabs`, `useCurrentApp` |
| `src/components/ui/` | shadcn/ui primitives (button, dialog, select, table, ...) |
| `src/shell/` | Login page, top bar, sidebar, app shell |
| `src/pages/<area>/` | One folder per area: `org`, `profile`, `app-overview`, `users`, `groups`, `roles`, `data`, `activities`, `shell`. `index.tsx` exports the page components; the router imports only from these files. Add area-specific API calls in `src/pages/<area>/api.ts` |
| `src/router.tsx` | Code-based TanStack Router tree. Org and app are path params |

Routes: `/login`, `/`, `/$org`, `/$org/profile`, `/$org/$app/{overview,users,groups,roles,data,activities,shell}`,
`/$org/$app/users/$user`, `/$org/$app/groups/$group`, `/$org/$app/roles/$role` (tabs in `?tab=`),
`/$org/$app/data` (search `collection`, `ql`, `limit`, `cursor`) and `/$org/$app/data/$collection/$entity`.

A page agent replaces only the files inside its own `src/pages/<area>/` folder. The routes stay
the same.

## Model: the Apache Usergrid portal

The page structure and flows follow the
[Apache Usergrid portal](https://github.com/apache/usergrid/tree/master/portal) (AngularJS 1.2,
Bootstrap 2). Losergrid is a clean-room project, so we copy the information architecture, not
Usergrid's code, CSS, icons or logo. The Losergrid logo is `docs/losergrid-logo.png`.

### Layout

- **Top bar:** logo, the signed-in admin's username, and links to profile, organizations and log out.
- **Left sidebar:** org selector; app selector with **Add New App**; the main menu with icons.
- **Main area:** page title, a secondary bar with tabs, then the content.
- **Dialogs:** create and delete actions open modal dialogs that ask for confirmation.
- **Help:** "(?)" tooltips on fields, with the validation rules shown inline.

### Sidebar menu

| Menu item | Route |
|---|---|
| Org Administration | `/org` |
| App Overview | `/app/:app/overview` |
| Users | `/app/:app/users` |
| Groups | `/app/:app/groups` |
| Roles | `/app/:app/roles` |
| Data | `/app/:app/data` |
| Activities | `/app/:app/activities` |
| Shell | `/app/:app/shell` |

The org is part of every route (`/:org/...`); it is left out above for brevity. Usergrid's
**Push** section is dropped, because push notifications are outside Losergrid's scope.

## Pages

| Page | Usergrid equivalent | Contents | API |
|---|---|---|---|
| Login | Login | Admin username and password | `POST /management/token` (`password`, `refresh_token`) |
| Register | Register | Create an org and its first admin. Shown only when `losergrid.auth.open-registration` is on | `POST /management/organizations` |
| Org Administration | Org Administration | Apps list and **Add New App**; org admins and **Add New Administrator**; org Client ID with **Regenerate Org Credentials** (the secret is shown once) | `/management/orgs/{org}/apps`, `/users`, `/credentials` |
| App Overview | App Overview | Collections and entity counts; app Client ID with **Regenerate**; **Re-index** button with the result; SDK how-to snippets | `GET /{org}/{app}` ❌, `/management/orgs/{org}/apps/{app}/credentials`, `POST /management/apps/{id}/reindex` |
| Users | Users | Searchable list (`ql`), create (username, name, email, password), bulk delete | `/{org}/{app}/users` |
| User › Profile | Profile | JSON editor for the entity; password change | `PUT /users/{user}` |
| User › Groups | Groups | Groups the user belongs to; add and remove | `/users/{user}/groups` |
| User › Roles | Roles | Assigned roles and direct permissions | `/users/{user}/roles`, `/users/{user}/permissions` |
| User › Graph | Graph | Outgoing connections by verb and `/connecting` | `/users/{user}/{verb}`, `/connecting/{verb}` |
| User › Activities | Activities, Feed | Post-activity form; the user's activities and a Feed sub-view (own activities plus followed users and groups), cursor paged | `/users/{user}/activities`, `/users/{user}/feed` |
| Groups | Groups | List, create (path, title), bulk delete | `/{org}/{app}/groups` |
| Group › Details, Members, Roles, Activities | Details, Members, Roles | Entity editor; members; assigned roles; post form and the group's activities and feed | `/groups/{group}/users`, `/groups/{group}/roles`, `/groups/{group}/activities` |
| Roles | Roles | List, create, delete (built-in roles cannot be deleted) | `/{org}/{app}/roles` |
| Role › Settings | Settings | Permissions table: path × GET / POST / PUT / DELETE checkboxes, **Add Permission**, path validation including `${user}`, `*` and `**` | `/roles/{role}/permissions` |
| Role › Users, Groups | Users, Groups | Members of the role; add and remove | `/roles/{role}/users`, `/roles/{role}/groups` |
| Data | Data | Collection list and **Create Collection**; query bar (method, path, `ql`, limit); results as a table or JSON; cursor paging | `/{org}/{app}/{collection}?ql=` |
| Data › Entity | Entity Detail | JSON editor with Save and Delete; connections; binary asset upload, download and `file-metadata` | `PUT`/`GET`/`DELETE` on the entity, binary `PUT`/`GET` |
| Activities | Activities | App activity stream, newest first (`order by created desc`, needs Solr), cursor paged | `/{org}/{app}/activities?ql=` |
| Shell | Shell | Console for raw REST calls (`get /users`, `post /books {...}`), with history and `help` | Any data-plane endpoint |
| Profile | Profile / Organizations | Admin account and the orgs it belongs to | `GET /management/users/me`; password change ❌ |

### API gaps to close first

| Gap | Needed by |
|---|---|
| `GET /{org}/{app}`: app metadata with its collections and entity counts (Usergrid has this) | App Overview, Data collection list |
| Admin password change | Profile |

There is no password-reset email (Usergrid's "Forgot password"). It needs mail delivery and is
left out.

## Stack

| Layer | Choice | Why |
|---|---|---|
| Language and build | TypeScript + Vite | Fast builds; typed API responses |
| UI | React | Largest ecosystem for admin apps |
| Routing | TanStack Router | Typed routes and search params (`ql`, `limit`, `cursor`) |
| Server state | TanStack Query | Caching, refetch after writes, cursor paging |
| Tables | TanStack Table | Sortable, selectable entity lists and bulk actions |
| Components | shadcn/ui (Radix + Tailwind CSS) | Accessible dialogs, menus and tabs; the code lives in this repo, so the design stays ours |
| Editors | CodeMirror 6 | JSON editing and validation; `ql` highlighting |
| Unit tests | Vitest + Testing Library | Components and API client |
| End-to-end tests | Playwright | Login, org and app setup, Data, Roles, Shell against a running server |
| Packaging | Quarkus Quinoa | Builds the UI in the Maven build and serves it from the API at `/portal`; one Docker image, same origin, no CORS |

## Auth in the browser

- Log in with `POST /management/token` (admin password grant).
- Keep the access token in memory and the refresh token in `sessionStorage`, not `localStorage`, to limit what a cross-site scripting bug could steal.
- On `401 expired_token`, use the refresh token once, then retry the request. Otherwise go to Login.
- On logout, revoke both tokens with `POST /management/token/revoke`.
- Hide what the admin cannot do, but rely on the server for enforcement.

## Build order

1. API: add `GET /{org}/{app}`.
2. Scaffold: Vite + React + TypeScript in this directory, and Quinoa in `losergrid-api` with `quarkus.quinoa.ui-dir=../losergrid-ui`.
3. App shell: Login, top bar, sidebar, org and app selectors, token refresh.
4. Org Administration and App Overview, including Re-index.
5. Data: query bar, results, entity editor, binary assets.
6. Users, Groups and Roles, including the permissions table.
7. Shell.
8. Activities, after the Phase 6 backend exists.
9. Playwright tests in `./mvnw verify`.
