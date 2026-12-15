# Privacy Policy

Short Message Secure (SMSecure) is designed with privacy as a core principle.

## Data Collection

SMSecure does **not automatically collect or transmit user data to external servers**.

Messages, contacts, and related metadata are processed and stored **locally on the device only**.

Diagnostic logs may be uploaded only when explicitly initiated by the user, as described below.

---

## Permissions

SMSecure requests only the permissions required for its core functionality:

* **SMS (READ, SEND, RECEIVE, WRITE)**
  Used to send, receive, and manage SMS messages.

* **MMS (RECEIVE_MMS, RECEIVE_WAP_PUSH)** 
  SMSecure declares MMS-related permissions  only to satisfy Android system requirements for default SMS applications. The app does not implement MMS functionality and does not process or store MMS content.

* **Contacts (READ_CONTACTS)**
  Used to display and select recipients.

* **Camera (CAMERA)**
  Used only for QR code scanning (identity verification).

* **Notifications (POST_NOTIFICATIONS)**
  Used to notify about incoming messages.

* **Network (INTERNET, ACCESS_NETWORK_STATE)**
  Used only for optional features (e.g., log sharing or external content when explicitly triggered by the user).

* **Phone State (READ_PHONE_STATE)**
  Used to determine network/service availability, manage SIM subscription associations, and diagnose subscription mapping issues.

* **Foreground Service (FOREGROUND_SERVICE, FOREGROUND_SERVICE_DATA_SYNC)**
  Used for short-lived internal tasks such as database migration.

* **Wake Lock (WAKE_LOCK)**  
  Used to keep the device awake during critical operations (e.g., database migration) to ensure tasks complete reliably.

---

## Diagnostic logs

SMSecure does not automatically collect or transmit diagnostic logs.

If a user explicitly chooses to submit a diagnostic log for troubleshooting, the log is sanitized before upload to remove known personal identifiers. Submitted logs are encrypted during transmission, used solely for diagnosing and resolving application issues, are not shared with third parties, and are automatically deleted within 14 days.

Diagnostic reports may include local subscription identifiers, subscription mappings, mapping conflict indicators, the presence of cryptographic identity keys, and session file counts to help diagnose SIM association and identity recovery issues. This subscription diagnostic information does not include phone numbers, ICCIDs, cryptographic key values, recipient identifiers, or session contents.

After a successful upload, the user may optionally enter and send a separate diagnostic description. This message is transmitted only when the user presses **Send message**, is linked to that diagnostic log, and is automatically deleted with the log within 14 days. It is not sent automatically and may be omitted.

Submitting diagnostic logs is optional. SMSecure can be used normally without submitting any diagnostic information.

---

## No Tracking

SMSecure:

* does **not include analytics**
* does **not include advertising**
* does **not include tracking libraries**
* does **not use third-party SDKs for data collection**

---

## Data Sharing

SMSecure does **not sell or share user data with third parties for advertising, analytics, or tracking**.

Diagnostic logs submitted explicitly by the user are transmitted only for troubleshooting purposes, as described above.

---

## Open Source

SMSecure is fully open source.
The source code is publicly available and can be audited by anyone.

---

## Summary

* ✔ No tracking
* ✔ No analytics
* ✔ No ads
* ✔ No automatic data collection
* ✔ Messages and contacts stay on device
* ✔ Diagnostic logs and optional descriptions are uploaded only when explicitly submitted by the user

---
