package com.Brafurries.API.internal;

/** Exposes the package-private clipping rule to tests in other packages. */
public final class NeverAccessedUserNameSyncTestAccess {
    private NeverAccessedUserNameSyncTestAccess() { }

    public static String clip(String value) {
        return NeverAccessedUserNameSync.clip(value);
    }
}
