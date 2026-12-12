import { storage } from '../../../hooks/use-storage';
import {
    enableLocationByDriver,
    fetchDeviceStatus,
    getOrCreateDeviceUid,
    registerDeviceSession,
    sendDeviceTrack,
    verifyLocationPin,
} from '../deviceControl';

describe('deviceControl', () => {
    beforeEach(() => {
        storage.removeItem('_nvan_device_uid');
        global.fetch = jest.fn();
    });

    it('persists a stable device_uid per device', () => {
        const first = getOrCreateDeviceUid();
        const second = getOrCreateDeviceUid();
        expect(first).toBeTruthy();
        expect(second).toBe(first);
    });

    it('registers device session and detects remote device logout (401)', async () => {
        (global.fetch as jest.Mock).mockResolvedValueOnce({
            ok: true,
            json: async () => ({
                data: {
                    session_active: true,
                    revoked: false,
                    device_uid: getOrCreateDeviceUid(),
                    device_label: 'Device 1',
                    location_sharing_enabled: true,
                    pin_required: true,
                },
            }),
        });

        const reg = await registerDeviceSession({
            host: 'https://fleetos.9er.me',
            userToken: 'tok_1',
            driverId: 'drv_1',
        });
        expect(reg?.device_label).toBe('Device 1');

        (global.fetch as jest.Mock).mockResolvedValueOnce({
            ok: false,
            status: 401,
        });

        const status = await fetchDeviceStatus({
            host: 'https://fleetos.9er.me',
            userToken: 'tok_1',
            driverId: 'drv_1',
        });
        expect(status?.revoked).toBe(true);
    });

    it('verifies location PIN and posts device track updates', async () => {
        (global.fetch as jest.Mock).mockResolvedValueOnce({
            ok: true,
            json: async () => ({ verified: true, pin_configured: true }),
        });

        const pinRes = await verifyLocationPin({
            host: 'https://fleetos.9er.me',
            userToken: 'tok_1',
            driverId: 'drv_1',
            pin: '4821',
        });
        expect(pinRes.verified).toBe(true);

        (global.fetch as jest.Mock).mockResolvedValueOnce({
            ok: true,
            status: 200,
        });
        const trackRes = await sendDeviceTrack({
            host: 'https://fleetos.9er.me',
            userToken: 'tok_1',
            driverId: 'drv_1',
            latitude: 23.0225,
            longitude: 72.5714,
        });
        expect(trackRes.ok).toBe(true);

        (global.fetch as jest.Mock).mockResolvedValueOnce({
            ok: true,
        });
        const enabled = await enableLocationByDriver({
            host: 'https://api-fleetos.9er.me',
            userToken: 'tok_1',
            driverId: 'drv_1',
        });
        expect(enabled).toBe(true);
    });
});
