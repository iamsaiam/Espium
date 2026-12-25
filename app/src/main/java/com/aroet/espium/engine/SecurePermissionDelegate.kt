package com.aroet.espium.engine

import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession

/**
 * Routes content, Android runtime, and media requests through Espium's permission flows.
 * Unsupported permission types are rejected by the browser view model.
 */
class SecurePermissionDelegate(
    private val requestContentPermission: (
        GeckoSession,
        GeckoSession.PermissionDelegate.ContentPermission,
    ) -> GeckoResult<Int>,
    private val requestAndroidPermissions: (
        GeckoSession,
        Array<out String>?,
        GeckoSession.PermissionDelegate.Callback,
    ) -> Unit,
    private val requestMediaPermission: (
        GeckoSession,
        String,
        Array<out GeckoSession.PermissionDelegate.MediaSource>?,
        Array<out GeckoSession.PermissionDelegate.MediaSource>?,
        GeckoSession.PermissionDelegate.MediaCallback,
    ) -> Unit,
) : GeckoSession.PermissionDelegate {
    override fun onAndroidPermissionsRequest(
        session: GeckoSession,
        permissions: Array<out String>?,
        callback: GeckoSession.PermissionDelegate.Callback,
    ) = requestAndroidPermissions(session, permissions, callback)

    override fun onContentPermissionRequest(
        session: GeckoSession,
        permission: GeckoSession.PermissionDelegate.ContentPermission,
    ): GeckoResult<Int> = requestContentPermission(session, permission)

    override fun onMediaPermissionRequest(
        session: GeckoSession,
        uri: String,
        video: Array<out GeckoSession.PermissionDelegate.MediaSource>?,
        audio: Array<out GeckoSession.PermissionDelegate.MediaSource>?,
        callback: GeckoSession.PermissionDelegate.MediaCallback,
    ) = requestMediaPermission(session, uri, video, audio, callback)
}
