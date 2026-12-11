package android.os

/** Minimal stub so the engine type-checks outside Android. */
class StatFs(path: String) {
    val availableBytes: Long get() = 0L
}
