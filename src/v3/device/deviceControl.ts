import { Platform } from 'react-native';
import { storage } from '../../hooks/use-storage';

const DEVICE_UID_KEY = '_nvan_device_uid';

export interface DeviceStatus {
    session_active: boolean;
    revoked: boolean;
    device_uid: string;
    device_number?: number | null;
    device_label?: string | null;
    location_sharing_enabled: boolean;
    location_control_updated_at?: string | null;
    pin_required: boolean;
}

export function getOrCreateDeviceUid(): string {
    const existing = storage.getString(DEVICE_UID_KEY);
    if (existing && existing.length > 0) {
        return existing;
    }
    const generated = `nvan-${Platform.OS}-${Date.now().toString(36)}-${Math.random().toString(36).slice(2, 10)}`;
    storage.set(DEVICE_UID_KEY, generated);
    return generated;
}

export function getDeviceMetadata(): { device_uid: string; device_name: string; platform: string } {
    return {
        device_uid: getOrCreateDeviceUid(),
        device_name: Platform.OS === 'web' ? 'Web Browser' : `${Platform.OS} Device`,
        platform: Platform.OS,
    };
}

function normalizeHost(host?: string): string {
    return (host || 'https://api-fleetos.9er.me').replace(/\/+$/, '');
}

function authHeaders(userToken: string): Record<string, string> {
    return {
        Accept: 'application/json',
        'Content-Type': 'application/json',
        Authorization: `Bearer ${userToken}`,
    };
}

export async function registerDeviceSession({
    host,
    userToken,
    driverId,
}: {
    host?: string;
    userToken: string;
    driverId?: string;
}): Promise<DeviceStatus | null> {
    const meta = getDeviceMetadata();
    const res = await fetch(`${normalizeHost(host)}/v1/nvan/driver/device-register`, {
        method: 'POST',
        headers: authHeaders(userToken),
        body: JSON.stringify({
            ...meta,
            driver_id: driverId,
        }),
    });
    if (!res.ok) {
        return null;
    }
    const json = (await res.json()) as { data?: DeviceStatus };
    return json?.data ?? null;
}

export async function fetchDeviceStatus({
    host,
    userToken,
    driverId,
}: {
    host?: string;
    userToken: string;
    driverId?: string;
}): Promise<DeviceStatus | null> {
    const { device_uid } = getDeviceMetadata();
    const params = new URLSearchParams({ device_uid });
    if (driverId) {
        params.set('driver_id', driverId);
    }
    const res = await fetch(`${normalizeHost(host)}/v1/nvan/driver/device-status?${params.toString()}`, {
        method: 'GET',
        headers: authHeaders(userToken),
    });
    if (res.status === 401) {
        return {
            session_active: false,
            revoked: true,
            device_uid,
            location_sharing_enabled: false,
            pin_required: false,
        };
    }
    if (!res.ok) {
        return null;
    }
    const json = (await res.json()) as { data?: DeviceStatus };
    return json?.data ?? null;
}

export async function verifyLocationPin({
    host,
    userToken,
    driverId,
    pin,
}: {
    host?: string;
    userToken: string;
    driverId?: string;
    pin: string;
}): Promise<{ verified: boolean; pin_configured?: boolean; message?: string }> {
    const res = await fetch(`${normalizeHost(host)}/v1/nvan/driver/verify-location-pin`, {
        method: 'POST',
        headers: authHeaders(userToken),
        body: JSON.stringify({
            driver_id: driverId,
            pin,
        }),
    });
    const json = (await res.json().catch(() => ({}))) as {
        verified?: boolean;
        pin_configured?: boolean;
        message?: string;
    };
    return {
        verified: Boolean(res.ok && json?.verified),
        pin_configured: json?.pin_configured,
        message: json?.message,
    };
}

export async function enableLocationByDriver({
    host,
    userToken,
    driverId,
}: {
    host?: string;
    userToken: string;
    driverId?: string;
}): Promise<boolean> {
    const { device_uid } = getDeviceMetadata();
    const res = await fetch(`${normalizeHost(host)}/v1/nvan/driver/enable-location`, {
        method: 'POST',
        headers: authHeaders(userToken),
        body: JSON.stringify({
            driver_id: driverId,
            device_uid,
        }),
    });
    return res.ok;
}

export async function sendDeviceTrack({
    host,
    userToken,
    driverId,
    latitude,
    longitude,
    speed,
    heading,
    isOnline,
}: {
    host?: string;
    userToken: string;
    driverId?: string;
    latitude: number;
    longitude: number;
    speed?: number | null;
    heading?: number | null;
    isOnline?: boolean;
}): Promise<{ ok: boolean; status: number }> {
    const meta = getDeviceMetadata();
    const res = await fetch(`${normalizeHost(host)}/v1/nvan/driver/device-track`, {
        method: 'POST',
        headers: authHeaders(userToken),
        body: JSON.stringify({
            ...meta,
            driver_id: driverId,
            latitude,
            longitude,
            speed: speed ?? null,
            heading: heading ?? null,
            is_online: isOnline ?? true,
        }),
    });
    return { ok: res.ok, status: res.status };
}
