# Local Drive

A private file drive served by this Mac. Each local account has its own root folder. The application uses Spring Boot, SQLite, and the Mac’s filesystem.

## Use the drive

From this project directory, create an account. The command prompts for a password in Terminal and stores a salted password hash. Usernames are case-sensitive.

```sh
./drive add-user alice
```

Start the server if it is stopped. The launcher uses the packaged JAR in this project.

```sh
./drive
```

Open [Local Drive](http://127.0.0.1:8787) on this Mac and sign in. Use the same admin command in another terminal to create additional accounts while the app runs.

1. Choose a file in the upload panel. To put it in a new or existing folder below the current one, enter a subfolder such as `Receipts/2026`. Uploads accept files up to 100 MiB and reject a name already used in that folder.
2. Click a folder to list its immediate contents. Use the folder path at the top to move back up.
3. Click a filename to download the original bytes under the original name.

## Admin dashboard

Open the [Admin dashboard](http://127.0.0.1:8787/admin) and sign in with an administrator’s Local Drive username and password. Administrators can also use **Admin dashboard** in the header of **My drive**.

- **Create user** adds a regular account with an empty private drive. Usernames are case-sensitive. Passwords must contain 8–256 characters.
- **Manage** shows usage in bytes, account status, and controls to change the limit, reset the password, or deactivate and reactivate a user.
- Set a storage limit in whole MiB. Enter `1024` for 1 GiB, `0` to pause uploads, or leave the field blank for unlimited storage. Each file is still limited to 100 MiB. Reducing a limit preserves stored files and prevents new uploads when the account is full.
- Password resets and deactivation revoke existing sessions. Deactivation keeps the user’s files for reactivation. You can change your own password using your current password. You cannot deactivate your own account.

The dashboard displays account details and storage totals. Each signed-in account can open only its own files. An administrator who resets a password knows the replacement and can sign in as that user.

To grant administrator access to an existing active account, use Terminal on the host Mac from the project directory. Replace `alice` with the intended username.

```sh
./drive grant-admin alice
```

Sign in again after granting the role. The previous password still works. The application upgrades existing databases on startup and keeps existing accounts active with unlimited storage until a limit is set.

## Storage and restarts

The default data directory is `~/Library/Application Support/Local Drive`. The SQLite database holds accounts and directory entries. The `objects` directory holds file contents under generated IDs. The server streams downloads and publishes a file in the directory listing after the upload completes.

Stop a foreground server with Control-C. Starting it again reopens the same data and prompts browser users to sign in again. The server binds to `127.0.0.1` on port 8787. To use another disk location, set `DRIVE_DATA_DIR` to an absolute directory for both server and account commands. To take a consistent backup, stop the app and copy the entire data directory.

## Build and test

The project targets Java 21 or later. Rebuild the executable with Maven. Run the end-to-end suite with Python 3.9 or later.

```sh
mvn package
python3 tests/test_drive.py
```

The suite uses temporary accounts, isolated storage, and independent browser sessions. It checks dashboard permissions, account changes, session revocation, competing uploads near a quota, private folder access, byte-for-byte downloads, interrupted transfers, sign-out, and restarts.
