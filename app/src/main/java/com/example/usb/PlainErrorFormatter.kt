package com.example.usb

import java.util.Locale

/**
 * Converts raw technical error messages into short, plain-language guidance for user-facing cards.
 * Raw error strings remain untouched in logs and on the Diagnostics screen.
 */
object PlainErrorFormatter {

    fun toPlainMessage(rawError: String?): String {
        val raw = rawError?.trim().orEmpty()
        if (raw.isEmpty()) return "Something went wrong. Check Diagnostics for details."
        val lower = raw.lowercase(Locale.US)

        return when {
            // USB detach / unplug
            lower.contains("enodev") ||
                lower.contains("usb detached") ||
                lower.contains("device detached") ||
                lower.contains("unplugged") ||
                lower.contains("removed") && lower.contains("usb") ->
                "USB disconnected. Check the cable and the OTG connection."

            // Another VPN active / standalone VPN conflict
            lower.contains("another vpn") ||
                lower.contains("vpn was revoked") ||
                lower.contains("vpn establish failed") ->
                "Another VPN is active, stop it first."

            // Blocklist download failure (must precede generic IOException USB check)
            lower.contains("blocklist") && (lower.contains("download") || lower.contains("failed") || lower.contains("http")) ->
                "Blocklist could not be downloaded, using the saved copy."

            // USB permission denied
            lower.contains("permission denied") ||
                lower.contains("usb permission") ->
                "USB access was denied. Replug the dongle and tap OK when Android asks for permission."

            // USB control/bulk I/O errors
            lower.contains("controltransfer") ||
                lower.contains("bulktransfer") ||
                lower.contains("ret=-1") ||
                lower.contains("returned -1") ||
                lower.contains("claiminterface") ||
                lower.contains("claim interface") ||
                lower.contains("opendevice") ||
                lower.contains("ioexception") ->
                "Could not talk to the USB dongle. Check the cable and OTG connection, then try again."

            // Wrong Wi-Fi password / MIC mismatch
            lower.contains("mic fail") ||
                lower.contains("mic error") ||
                lower.contains("wrong password") ||
                lower.contains("wrong passphrase") ||
                lower.contains("psk") ->
                "Wi-Fi password looks wrong. Check the password and try again."

            // Local certificate unreadable / unverified warning (non-blocking — must run before generic "signing" check)
            lower.contains("could not verify the signature") ||
                lower.contains("could not read the update signing certificate") ->
                "Could not verify the signature, Android will verify it during install"

            // APK signing mismatch
            lower.contains("different key") ||
                lower.contains("status_failure_conflict") ||
                lower.contains("signing") ->
                "This update uses a different signing key. Uninstall the app once, then install the new version."

            // APK install permission
            lower.contains("unknown app") ||
                lower.contains("allow from this source") ||
                lower.contains("install_packages") ->
                "Allow installing unknown apps for USB Switcher, then tap Install again."

            // Storage full
            lower.contains("status_failure_storage") ||
                lower.contains("insufficient storage") ||
                lower.contains("no space") ->
                "Not enough free storage space. Free some space and try again."

            // GitHub rate limit
            lower.contains("too many checks. will check again") ->
                raw

            lower.contains("rate limit") ||
                lower.contains("http 429") ||
                lower.contains("429") ||
                lower.contains("http 403") ->
                "GitHub temporarily limited update checks. Please wait a little while and try again."

            // Network offline / DNS
            lower.contains("no internet") ||
                lower.contains("offline") ||
                lower.contains("unknownhost") ||
                lower.contains("network is unreachable") ||
                lower.contains("connectexception") ||
                lower.contains("failed to connect") ||
                lower.contains("dns lookup") ->
                "No internet connection. Check your connection and try again."

            // DHCP / IP address
            lower.contains("dhcp") ->
                "Could not get an IP address from the router. Try connecting again."

            // APK download incomplete / invalid ZIP
            lower.contains("download incomplete") ||
                lower.contains("not a valid apk") ||
                lower.contains("missing androidmanifest") ||
                lower.contains("html instead of apk") ||
                lower.contains("sha-256 mismatch") ->
                "Update file is incomplete, try downloading again."

            // Update coming soon
            lower.contains("coming soon") ||
                lower.contains("asset not ready") ->
                "Update is still uploading. Please wait for the countdown."

            // Stage stuck / watchdog
            lower.contains("stuck at ") ->
                raw

            // Previous exit reasons
            lower.contains("low_memory") ||
                lower.contains("out of memory") ||
                lower.contains("lmk") ->
                "App closed because the system ran out of memory."

            lower.contains("reason_anr") ||
                lower.contains("stopped responding") ->
                "App closed because it stopped responding."

            lower.contains("crash_native") ||
                lower.contains("low-level crash") ->
                "App closed due to a low-level system error."

            // Timeout
            lower.contains("timeout") ||
                lower.contains("timed out") ->
                "The connection took too long and timed out. Move closer to the router or try again."

            // Firmware / dongle stuck
            lower.contains("firmware not running") ||
                lower.contains("firmware not cached") ||
                lower.contains("com_reg0") ->
                "The dongle is not ready yet. Unplug it for 3 seconds, plug it back in, and retry."

            // AP not found
            lower.contains("ap not found") ||
                lower.contains("network not found") ->
                "Could not find that 2.4 GHz Wi-Fi network. Move closer to the router and scan again."

            // Already looks plain and readable without raw stack/exception noise
            !raw.contains("Exception") &&
                !raw.contains("0x") &&
                !raw.contains("ret=") &&
                !raw.contains("HTTP ") &&
                !raw.contains("STATUS_") &&
                raw.length <= 110 -> raw

            else -> "Connection error occurred. Open Diagnostics for technical details."
        }
    }
}
