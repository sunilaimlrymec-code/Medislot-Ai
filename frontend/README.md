# MediSlot AI frontend

This standalone JavaScript project uses React, Vite, Tailwind CSS, React Router, Axios, and Lucide React. It lives outside the Maven reactor.

## Install and run

Use Node.js 22.20 or later on the Node 22 line, or a newer supported LTS release, with npm. Run these commands from the repository root.

```powershell
cd frontend
npm ci
npm run dev
```

Open [http://localhost:5173](http://localhost:5173). Vite exits if port 5173 is occupied. Use `npm run lint` to run ESLint and `npm run build` to write the production bundle to `dist/`.

## Routes and theme

- `/` introduces doctor discovery, booking, and the scheduling assistant. The header links jump to landing sections.
- `/login` signs in existing accounts and `/register` creates patients.
- `/patient/dashboard`, `/doctor/dashboard`, and `/admin/dashboard` are the signed-in landing pages. Guests go to login. Signed-in users requesting a route for another role or either account form go to their own dashboard.
- Other paths show the Not Found page.

The theme follows the system preference until a visitor explicitly toggles it. The only application value persisted in local storage is the theme preference. Shared design tokens and Tailwind utilities live in `src/index.css`.

## Gateway

`VITE_API_BASE_URL=/api/v1` is documented in `.env.example` and defaults to that same relative path. The Axios client restricts requests to Gateway routes and the Vite development proxy forwards them to `http://localhost:8080` without rewriting.

A production host will need SPA fallback for browser routes and same-origin forwarding for `/api/v1` to the Gateway. Vite's development proxy applies only to the dev server. Keep credentials in backend configuration.

## Authentication

| Gateway route | Request and response |
| --- | --- |
| `POST /api/v1/auth/login` | Send `email` and `password`. HTTP 200 returns `accessToken`, `tokenType` (Bearer), and `expiresIn` (900 seconds in the current backend). |
| `POST /api/v1/auth/register` | Send `email`, `password`, and `displayName`. HTTP 201 returns the patient profile. HTTP 409 indicates a duplicate email. Password confirmation stays on the form. |
| `GET /api/v1/patients/me` | Patient bearer JWT required. HTTP 200 returns `patientId`, `userId`, `email`, `role`, and `displayName`. |

AuthProvider keeps the session in React memory. It reads the JWT's `sub`, `role`, and `exp` for routing and expiry. Gateway and Patient Service validate the token and enforce authorization. The Axios client adds the bearer header to protected Gateway requests. A 401 for the current token clears the session. A 403 displays an access-denied message where the request is handled. Logout, full reload, and expiry require sign-in again. The app only persists the theme preference.

### Start the authentication backend

Use the existing isolated MySQL instance on port **3307**. Start only Patient Service on **8081** and Gateway on **8080**. Inject the same existing `JWT_SIGNING_KEY` into both through the local environment. Configure Patient Service with the scoped database username and password, its existing 3307 JDBC URL with TLS, and `SPRING_FLYWAY_ENABLED=false`. Keep `MEDISLOT_BOOTSTRAP_ADMIN_ENABLED=false`. Supply secrets through masked local input or existing environment injection. From the repository root, run each service in its own configured shell.

```powershell
mvn -pl patient-service spring-boot:run
mvn -pl api-gateway spring-boot:run
```

## Patient dashboard and discovery

- `/patient/dashboard` shows the signed-in patient's name, profile summary, and appointment overview.
- `/patient/profile` shows the display name, email address, and account role. The profile is read-only.
- `/patient/doctors` lists active doctors and supports exact, case-insensitive specialization filtering. Doctor cards link to `/patient/doctors/:doctorId` and its availability section.
- `/patient/appointments` shows the patient's own paginated appointment records. Billing opens patient bill history. The AI assistant remains pending.

| Gateway read | Query and response |
| --- | --- |
| `GET /api/v1/patients/me` | Patient bearer JWT required. Returns the current patient profile. |
| `GET /api/v1/doctors` | Optional `specialization`, zero-based `page`, and `size`. Returns `items`, `page`, `size`, and `totalElements`. |
| `GET /api/v1/doctors/{doctorId}` | Uses the directory UUID. Returns the active doctor's name, specialization, qualifications, experience, fee, currency, and optional description. |
| `GET /api/v1/slots` | Requires `doctorId`, UTC ISO-8601 `from` and `to`, and accepts `page` and `size`. The backend returns only future, available, non-retired and unreserved slots wholly inside the range. |
| `GET /api/v1/appointments` | Accepts `page` and `size`. Returns the caller's records ordered by most recent booking. The API does not filter by appointment date or status. |

The date picker treats the selected day as an Asia/Kolkata calendar day and sends its midnight boundaries as UTC instants. December 27, 2026 maps to December 26 at 18:30 UTC through December 27 at 18:30 UTC. Times are formatted in Asia/Kolkata and labelled IST regardless of the browser's time zone.

Appointment groups reflect the displayed page. Upcoming means confirmed with a start time in the future when the page loads. The total comes from the API's `totalElements`. Doctor names are looked up once per distinct doctor on the displayed page, and records remain visible if a doctor is unavailable.

The discovery screens also require Doctor Service on **8082** and Appointment Service on **8083**. For isolated verification, configure their scoped JDBC connections on **3307**, inject the existing shared signing key, disable Flyway and set `APPOINTMENT_BILLING_DELIVERY_ENABLED=false`.

## Appointment management

Select an available slot on a doctor's details page to review the doctor, date, time in IST, and consultation fee. The confirmation dialog submits only after the patient confirms. My Appointments shows read-only history and offers cancellation and rescheduling on confirmed appointments. Rescheduling shows the current and proposed time, uses another available slot with the same doctor, and preserves the appointment ID and fee.

| Gateway mutation | Request and successful result |
| --- | --- |
| `POST /api/v1/appointments` | `slotId` and `Idempotency-Key`. HTTP 201 returns a confirmed appointment. |
| `POST /api/v1/appointments/{id}/reschedule` | Destination `slotId` and `Idempotency-Key`. HTTP 200 returns the updated appointment. |
| `POST /api/v1/appointments/{id}/cancel` | Bodyless request. HTTP 200 returns a cancelled appointment, which remains in history. |

Booking and rescheduling each generate one `crypto.randomUUID()` key after explicit confirmation. This requires a secure browser context such as HTTPS or localhost. After an uncertain response, the app checks patient appointment pages before displaying success or offering an explicit identical retry. That retry uses the original key. Cancelling has no idempotency key, so an uncertain cancellation offers a status check. An unresolved operation remains available to review while the patient stays signed in. A reload or sign-out clears the in-memory key, so review appointment history before starting another request.

Success and conflicts refresh the affected appointment and slot reads. Booking shows the backend-confirmed fee and status. The AI assistant remains pending.

## Patient bills and simulated payments

`/patient/billing` shows API-paginated invoice history. `/patient/billing/:billId` displays the invoice, appointment reference, consultation and total amounts in INR, payment status, and issue and payment times in IST. The Gateway routes `GET /api/v1/bills` and `GET /api/v1/bills/{id}` to Billing Service, which checks ownership.

Pending bills offer a simulated payment confirmation with no card, UPI, or bank fields. Confirming sends a bodyless `POST /api/v1/bills/{id}/payments` with an `Idempotency-Key`. Billing returns HTTP 201 and the updated bill. The browser generates one key with `crypto.randomUUID()` on confirmation and keeps it in memory for that payment. After an uncertain response, the app checks bill status first. A confirmed PAID bill refreshes history and details. A still-pending bill can be retried explicitly with the original key. Signing out or refreshing clears the key. Review the bill before starting another payment.

## Doctor workspace

The doctor dashboard shows the signed-in doctor's name, professional profile and fee, published schedule overview, and paginated assigned appointments. The navigation includes **Manage profile**, **Manage schedule**, and **My appointments**. Doctor pages require the Doctor role.

| Gateway route | Doctor workspace contract |
| --- | --- |
| `GET /api/v1/doctors/me` | Resolves the caller's active professional profile via the existing account-to-profile lookup. Returns the profile DTO or 404 if an active profile is missing. Gateway and Doctor Service both require the Doctor role. |
| `POST /api/v1/doctors`, `PATCH /api/v1/doctors/{doctorId}` | Set up or update the signed-in doctor's profile after confirmation. The form supports name, specialization, qualifications, experience from 0 to 100, and a nonnegative INR fee with up to ten whole digits and two decimal places. |
| `GET /api/v1/doctors/{doctorId}/schedule` | Lists published windows and their active or retired state. |
| `POST /api/v1/doctors/{doctorId}/schedule`, `PUT` and `DELETE /api/v1/doctors/{doctorId}/schedule/{scheduleId}` | Create, edit, or retire after confirmation. Create and edit send `date`, `startTime`, `endTime`, `timeZone`, and `slotDurationMinutes`. |
| `POST /api/v1/doctors/{doctorId}/schedule/publication` | Explicitly retries the existing pending publication. The optional `expectedCommandId` is used only if supplied by the backend. The current response returns `scheduleId`, `publicationStatus`, and `schedule`. |
| `GET /api/v1/appointments` | Returns the Doctor's assigned appointments with pagination metadata. The UI shows a neutral patient label because the response has no patient name. |
| `POST /api/v1/appointments/{id}/complete` | Bodyless completion for the assigned doctor after the end of a confirmed appointment. The screen shows the resulting status after confirmation. Completion lifecycle and billing delivery are owned by the backend. |

The calendar groups stored UTC instants by their Asia/Kolkata date. Forms submit local IST values with `timeZone: Asia/Kolkata`. Slot previews require a same-day window, whole slots of 5–240 minutes aligned from midnight, and no overlap with the loaded active windows. HTTP 202 leaves the previously published list in view. The API does not include pending commands in schedule reads, so the retry action remains available after reload. The UI does not generate command IDs or retry mutations automatically.

Live isolated verification requires Gateway, Patient, Doctor, and Appointment, with the existing shared signing key and scoped 3307 JDBC credentials. Doctor checks its linked identity through Patient Service using the existing `DOCTOR_IDENTITY_TOKEN`. Doctor and Appointment share the existing `DOCTOR_PUBLICATION_TOKEN` for publication. Flyway and background billing delivery stay disabled for the eventual schedule verification.

## Admin workspace

The Admin dashboard shows the API totals for active doctor profiles, appointments, and bills. The Doctor directory supports exact specialization filtering, pagination, and read-only details. Appointment monitoring shows IST times, status, and fee, with a neutral patient label because the API supplies no patient names. Admin can confirm cancellation or same-doctor rescheduling of a confirmed appointment through the same flow as Patient. Doctor completion is available only in the Doctor workspace.

| Gateway route | Admin contract |
| --- | --- |
| `POST /api/v1/admin/doctor-accounts` | Confirm `email` and `password` to create a Doctor login. HTTP 201 returns `userId`, `email`, and `role`. HTTP 409 reports a duplicate email. The password minimum is 12 characters and the BCrypt limit is 72 UTF-8 bytes. |
| `GET /api/v1/doctors`, `GET /api/v1/doctors/{doctorId}` | Active professional profiles with exact case-insensitive specialization filtering on the directory. |
| `GET /api/v1/appointments` | Paged platform appointments. The existing cancel and same-doctor reschedule endpoints also authorize Admin. |
| `GET /api/v1/admin/bills` | Paged bill references, appointment references, INR amounts, statuses, and creation or payment times. Admin billing is read-only. |

Appointment and bill lists accept `page` and `size` only. Account listing, activation, and deactivation have no supported authorized API. Creating a Doctor login leaves professional profile setup to the doctor.

## Verification

Phase 11.1 passed dependency installation, ESLint with zero warnings, a production build, and startup on port 5173 with Node 22.20.0 and npm 10.9.3. Headless Chrome verified the landing page at 1440, 768, and 390 pixels, mobile navigation, login and registration placeholders, role redirects, the Not Found page, system theme changes, theme persistence, and visible keyboard focus. Chrome recorded zero console errors and zero backend API requests.

Phase 11.2 is complete. ESLint and the production build passed. Headless Chrome checked login and registration rendering, required and malformed-email validation, password visibility, guest route guards, light and dark mode, and layouts at 1440, 768, and 390 pixels. Mocked Axios responses covered HTTP 400, 401, 403, 404, 409, 429, 500 and network failure.

On December 13, 2026, the live verifier reused Sanjay's patient account and the doctor account linked to Dr. Shreyas Kulkarni on isolated MySQL **3307**. Guarded recovery verified TLS authentication and unchanged grants for the scoped Patient database account. The verifier reused the locally chosen password in memory and started only Patient Service and Gateway.

- Two patient and two doctor sign-ins verified loading states, dashboard redirects, and cross-role restrictions. The patient profile returned through Gateway, and the doctor's protected profile request returned HTTP 403 while preserving the session.
- Logout and full refresh cleared authentication. Advancing the browser clock past the patient JWT's expiry showed the session-expired message. An intercepted HTTP 401 also cleared the doctor's session.
- Browser-intercepted registration confirmed loading, duplicate-email feedback, and success with a redirect to login. Both requests were fulfilled while Gateway was stopped.
- Chrome reported no unexpected console errors. The verifier stopped both temporary services. Live admin sign-in is deferred to Phase 11.6 because the isolated database had no active admin account. [Live verification log](../database/phase-11.2-live.log)

Phase 11.3 is complete. ESLint and the production build passed. Offline headless Chrome used the previously approved patient, doctor, cancelled appointment and slot records through a mock Axios adapter. It checked the dashboard and profile, doctor filtering and details, pagination controls, appointment grouping, loading and retry behavior, empty slots, UTC request boundaries and IST display. Mobile navigation and light/dark mode passed, with no horizontal overflow at 1440, 768 and 390 pixels.

On December 13, 2026, the live verifier confirmed both approved slots were available on isolated MySQL 3307 before starting Gateway, Patient, Doctor and Appointment. It verified TLS and unchanged grants after the locally approved scoped Patient password recovery. One Sanjay JWT covered the React dashboard, read-only profile, patient appointment history, Cardiology filter, Dr. Shreyas Kulkarni's INR 800.00 fee, and guest and cross-role restrictions. Chrome used UTC and displayed both live December 27 slots as **10:00–10:30 IST** and **10:30–11:00 IST**. The application checks used read endpoints after sign-in. Chrome reported zero console errors, and the verifier stopped all four temporary services. [Live verification log](../database/phase-11.3-live.log)

Phase 11.4 is complete. ESLint and the production build passed. Offline Chrome checked confirmation and dismissal, duplicate submission prevention, booking conflict recovery, history reconciliation and same-key retry, preservation of the original appointment after a failed reschedule, successful rescheduling and cancellation, pagination, and role guards. Offline runs generated four approved keys in total. The final no-key check covered focus, IST review with Chrome set to UTC, light/dark mode and the mobile dialog at 390 pixels, with no overflow at 768 or 1440 pixels. Gateway requests were blocked during offline browser testing.

Essential live verification completed on **December 13, 2026 at 13:12:30 IST** on isolated MySQL **3307**. Sanjay explicitly confirmed the React booking through Gateway with Dr. Shreyas Kulkarni for December 27 at **10:00–10:30 IST**, rescheduled to **10:30–11:00 IST** with the same doctor, and cancelled the appointment. React retained the cancelled appointment in history.

Read-only database checks after each operation confirmed that appointment `62852f42-e7bd-4187-9db7-7d76babaf986` kept the same ID and the original **INR 800.00** fee. The run used exactly **one Sanjay login JWT, three live mutation requests, and two browser-generated idempotency keys**. It left **one new cancelled appointment and two completed receipt rows**, released both approved slots, and left the proposal count unchanged.

Guarded Patient MySQL credential recovery verified TLS authentication and unchanged grants. The verifier reused the recovered password in memory and stopped all four temporary services. Chrome reported zero console errors. [Live verification log](../database/phase-11.4-live.log)

Phase 11.5 passed ESLint, the production frontend build, and Maven packaging of Doctor Service and Gateway. Offline Chrome reused approved fixtures to verify the dashboard, profile validation and confirmation, schedule calendar and list, slot preview and creation, overlap handling, reservation conflict on retirement, HTTP 202 with the published window retained, explicit publication retry, assigned appointments, intercepted completion, and role guards. It ran with the browser set to UTC at 1440, 768, and 390 pixels, checked dark mode, and recorded zero Gateway requests and zero console errors.

Phase 11.5 essential live verification completed on **December 13, 2026 at 14:29:42 IST** on isolated MySQL **3307**. One Doctor JWT verified the dashboard, ownership-checked profile, calendar, schedule list, and all eight assigned appointments. Guarded Patient database credential recovery verified TLS and unchanged grants. [Read-only inventory](../database/phase-11.5-readonly.log)

| React operation through Gateway | HTTP | Verified database result |
| --- | --- | --- |
| Change consultation fee | 200 | INR 950.00, publication revision 7 |
| Restore consultation fee | 200 | INR 800.00, publication revision 7 |
| Create December 29 schedule, 11:00–12:00 IST | 201 | Two available 30-minute slots, synchronized revision 8 |
| Shorten to 11:00–11:30 IST | 200 | First slot available and second retired, synchronized revision 9 |
| Retire the temporary schedule | 200 | Schedule inactive and both slots retired, synchronized revision 10 |

All five mutations had read-only checkpoints. The final comparison found one new retired schedule and two retired slots, three accepted publication commands, and no pending publication. The original profile, December 27 schedule, all eight appointments, unrelated checked records, and bill count were preserved. Chrome reported zero unexpected console errors, and all four temporary services stopped. Live appointment completion is deferred because no assigned appointment was eligible. [Live verification log](../database/phase-11.5-live.log)

Phase 11.6 bootstrap created exactly one active Admin account on isolated MySQL 3307 on December 13, 2026 at 16:44:10 IST. It verified BCrypt storage and preserved existing account metadata and patient profiles. Temporary Patient Service stopped and zero login JWTs were issued during bootstrap. [Bootstrap log](../database/phase-11.6-admin-bootstrap.log)

Phase 11.6 ESLint and the production build passed. Offline Chrome verified dashboard totals and loading, Doctor account validation and confirmation, duplicate prevention, intercepted duplicate and success responses, directory filtering and details, appointment monitoring and intercepted cancellation, reschedule review, billing retry and empty states, pagination controls, and Admin role guards. Chrome rendered IST with its time zone set to UTC, and checked light and dark layouts at 1440, 768, and 390 pixels. The passing run recorded zero Gateway requests, new identifiers, or browser console errors. [Offline browser log](../database/phase-11.6-offline.log)

Phase 11.6 completed on **December 13, 2026 at 19:25:03 IST**. The read-only continuation logged a sanitized **HTTP 200** for Admin sign-in. Dashboard totals matched isolated MySQL 3307 with **one active doctor, eight appointments, and two bills**. The live browser verified Cardiology filtering and doctor details, paged appointments in IST, bill references and amounts, cross-role redirects, authenticated HTTP 403, and guest HTTP 401. The continuation used one JWT and zero mutation requests. Counts stayed unchanged, Chrome reported no unexpected console errors, and all five temporary services stopped. Admin mutation forms were exercised offline only. [Original live log](../database/phase-11.6-live.log) · [Passing continuation](../database/phase-11.6-live-continuation.log)

Phase 11.7 passed ESLint, production build, and the offline read-only Chrome checks using the approved pending and paid bills. The browser verified history, invoice details, payment eligibility, confirmation and dismissal, pagination controls, loading, retry, empty states, the guest redirect, and IST rendering with Chrome set to UTC. Responsive light and dark checks passed at 1440, 768, and 390 pixels. [Read-only browser log](../database/phase-11.7-offline.log)

The payment-only Chrome check verified explicit confirmation, duplicate submission prevention, reconciliation after an uncertain response, reuse of the same key on explicit retry, and the final PAID invoice at 19:30 IST with the payment action removed. It used one UUID across two intercepted attempts, with zero Gateway requests and zero browser console errors. [Payment browser log](../database/phase-11.7-payment-offline.log)

Live verification passed on December 13, 2026. React showed Sanjay's existing INR 800 pending bill in history and details. Gateway returned HTTP 200 for sign-in and HTTP 201 for the single explicitly confirmed simulated payment. The same invoice displayed PAID at 19:59 IST and no longer offered payment. The run used one login JWT, one browser-generated key, and one payment request, with zero Chrome console errors. Read-only checks on isolated MySQL port 3307 matched the stored key hash and payment timestamp and confirmed that other application records were unchanged. Patient and Billing credential recovery verified TLS and unchanged grants. Temporary Gateway, Patient and Billing services stopped after verification. [Live verification log](../database/phase-11.7-live.log)

### Patient AI Assistant

Open **MediSlot AI Assistant** at `/patient/assistant` while signed in as a Patient. The assistant can find doctors by specialization, show doctor details and available slots, list your appointments, and propose booking, rescheduling, or cancellation. Cards show service-provided results with INR and IST formatting.

| Gateway request | Contract |
| --- | --- |
| `POST /api/v1/assistant/messages` | Send a message of at most 1,000 characters and the server-issued `conversationId` when continuing. The response contains a status, message, and optional structured results or proposal. |
| `POST /api/v1/appointment-proposals/{id}/confirm` | Send a bodyless request only after the patient clicks **Confirm**. The response contains the updated appointment. |

The conversation ID and transcript stay in page memory and clear on New Conversation, logout, or leaving the page. Dismiss closes the proposal locally. Expired proposals cannot be confirmed from the UI. If Gateway returns a conflict or the confirmation outcome is uncertain, review My Appointments before requesting another change. Confirmation requests are never retried automatically.

Phase 11.8 passed ESLint, production build, and offline Chrome checks for Patient access, doctor and appointment cards, IST availability, conversation reset, clarification, explicit confirmation, duplicate prevention, uncertainty, conflicts, expiry, dismissal, and responsive light and dark layouts. Chrome used existing fixtures and intercepted responses with zero Gateway requests, new identifiers, or console errors. [Offline Chrome verification](../database/phase-11.8-offline.log)

Live verification finished on December 13, 2026 at **20:36:07 IST** on isolated MySQL 3307. Gemini selected the MCP discovery and availability tools in two paid turns. React displayed Dr. Shreyas Kulkarni in Cardiology at INR 800.00, then showed December 27 availability from 10:00 to 10:30 and 10:30 to 11:00 IST using the same server-issued conversation UUID. The run used one Sanjay JWT and created zero proposals or appointment mutations. The application tables were unchanged, Chrome reported zero console errors, and all six temporary services stopped. Proposal confirmation, cancellation and rescheduling UI behavior was exercised with intercepted responses. [Live verification](../database/phase-11.8-live.log)

### Phase 11.9 integration regression

ESLint, the production build, and offline Chrome passed. The regression exercised all three dashboards, role redirects, empty login validation, logout navigation, doctor discovery, Doctor schedule review, Patient booking, cancellation and rescheduling review, billing loading and error recovery, paid bill display, and assistant history. Chrome checked desktop, tablet and mobile widths, dark mode, mobile navigation, rejection of external API URLs, and browser storage. It recorded zero Gateway requests, mutations, new identifiers, or console errors. [Offline regression log](../database/phase-11.9-offline.log)

Prior verification covers real JWT expiry, refresh and 401 handling, approved appointment and schedule mutations, simulated payment and same-key retry, and chatbot proposal confirmation behavior. [Authentication](../database/phase-11.2-live.log) · [Appointments](../database/phase-11.4-live.log) · [Schedules](../database/phase-11.5-live.log) · [Payments](../database/phase-11.7-payment-offline.log) · [Assistant](../database/phase-11.8-offline.log)

### Phase 12 local production preview

The final Vite production build passed. The root PowerShell launcher serves `frontend/dist` at `http://localhost:4173` and uses the same relative `/api/v1` Gateway proxy as development. The React build uses no backend credentials. See the launch and shutdown commands and the pending full-system smoke plan. [Local launch](../README.md#phase-12-local-launch)

### Manual verification

1. Open the landing page on desktop and narrow the viewport to exercise the mobile menu and stacked layout.
2. Open login and registration, submit each empty form, and check the field errors. Visit a nested role route as a guest and confirm it redirects to login.
3. Toggle the theme and refresh. With live approval and an existing account, verify the assigned dashboard, cross-role redirection, logout, and reload.
4. Tab through the page and check the visible focus indicators and skip link.
