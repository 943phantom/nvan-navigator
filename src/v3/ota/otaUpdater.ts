import { Alert, NativeModules, Platform } from 'react-native';

export const DEFAULT_OTA_MANIFEST_URL = 'https://nvan-navigator.pages.dev/ota/android-manifest.json';

const MIN_CHECK_INTERVAL_MS = 10 * 60 * 1000;
let lastCheckedAt = 0;
let lastPromptedVersion = 0;

export function markOtaBundleHealthy(): void {
    if (Platform.OS !== 'android') return;
    const service = NativeModules.NvanOtaService;
    service?.markBundleHealthy?.().catch?.(() => {});
    service?.consumeLastNativeCrash?.()
        ?.then?.((trace: string | null) => {
            if (trace) {
                Alert.alert('Previous Crash Report', trace);
            }
        })
        ?.catch?.(() => {});
}

export async function checkForOtaUpdate(options: { force?: boolean; manifestUrl?: string } = {}): Promise<{
    updated: boolean;
    reason?: string;
    bundleVersion?: number;
}> {
    if (Platform.OS !== 'android') {
        return { updated: false, reason: 'unsupported_platform' };
    }

    const service = NativeModules.NvanOtaService;
    if (!service?.checkAndDownloadUpdate) {
        return { updated: false, reason: 'native_module_unavailable' };
    }

    const now = Date.now();
    if (!options.force && now - lastCheckedAt < MIN_CHECK_INTERVAL_MS) {
        return { updated: false, reason: 'rate_limited' };
    }
    lastCheckedAt = now;

    try {
        const result = await service.checkAndDownloadUpdate(options.manifestUrl || DEFAULT_OTA_MANIFEST_URL);
        if (result?.updated && result.bundleVersion && result.bundleVersion !== lastPromptedVersion) {
            lastPromptedVersion = result.bundleVersion;
            Alert.alert(
                'Update Ready',
                `NVAN Navigator micro-update #${result.bundleVersion} has been downloaded. Restart now to apply, or it will apply automatically on next launch.`,
                [
                    { text: 'Later', style: 'cancel' },
                    {
                        text: 'Restart Now',
                        onPress: () => {
                            service.reloadApp?.().catch?.(() => {});
                        },
                    },
                ]
            );
        }
        return result ?? { updated: false };
    } catch {
        return { updated: false, reason: 'check_failed' };
    }
}
