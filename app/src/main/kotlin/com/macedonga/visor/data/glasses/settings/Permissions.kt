package com.macedonga.visor.data.glasses.settings


/**
 * The glasses' grants to phone apps, as the Meta app keeps them in RLDrive: namespace [PERMISSIONS_NAMESPACE], type
 * `permission_manifest`, uri `<package>_<permission>`, a FlexBuffers map of `app_package`, `permission` and
 * `user_consent` (`ALWAYS`, `ONCE` or `NEVER`). The Display's permission bridge answers toolkit apps from them.
 */
const val PERMISSIONS_NAMESPACE = "ecosystem_permissions"

