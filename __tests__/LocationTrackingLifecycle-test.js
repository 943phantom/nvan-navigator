import React from 'react';
import ReactTestRenderer from 'react-test-renderer';
import { NativeModules, View } from 'react-native';
import { check, RESULTS } from 'react-native-permissions';
import { LocationProvider, isLocationTrackingAllowed } from '../src/contexts/LocationContext';

let mockAuthState;
const mockSetLocation = jest.fn();
const mockAdapter = { host: 'https://api.fleetbase.io', namespace: 'fleet-ops/v1' };

const mockNvanLocationService = {
    startTracking: jest.fn(() => Promise.resolve(true)),
    updateConfig: jest.fn(() => Promise.resolve(true)),
    stopTracking: jest.fn(() => Promise.resolve(true)),
    getCurrentPosition: jest.fn(),
    isIgnoringBatteryOptimizations: jest.fn(() => Promise.resolve(true)),
    requestIgnoreBatteryOptimizations: jest.fn(() => Promise.resolve(true)),
    openPowerManagerSettings: jest.fn(() => Promise.resolve(true)),
};

jest.mock('react-native-permissions', () => ({
    check: jest.fn(),
    PERMISSIONS: {
        ANDROID: { ACCESS_FINE_LOCATION: 'android.permission.ACCESS_FINE_LOCATION' },
        IOS: { LOCATION_WHEN_IN_USE: 'ios.permission.LOCATION_WHEN_IN_USE' },
    },
    RESULTS: { DENIED: 'denied', BLOCKED: 'blocked', GRANTED: 'granted' },
}));

jest.mock('../src/v3/device/deviceControl', () => ({
    getOrCreateDeviceUid: () => 'test-device-uid',
}));

jest.mock('@fleetbase/sdk', () => ({
    Place: class Place {},
    Point: class Point {},
}));

jest.mock('../src/contexts/AuthContext', () => ({
    useAuth: () => mockAuthState,
}));

jest.mock('../src/hooks/use-storage', () => () => [{}, mockSetLocation]);
jest.mock('../src/hooks/use-fleetbase', () => () => ({ adapter: mockAdapter }));
jest.mock('../src/utils', () => ({
    isEmpty: (value) => !value || Object.keys(value).length === 0,
}));

const driver = { id: 'driver-1' };
const renderProvider = () => (
    <LocationProvider>
        <View />
    </LocationProvider>
);

// The provider keeps a one-minute position interval while mounted; unmount
// every tree so it never fires into a torn-down environment.
const mounted = [];
const mount = () => {
    const renderer = ReactTestRenderer.create(renderProvider());
    mounted.push(renderer);
    return renderer;
};

describe('location tracking lifecycle', () => {
    afterEach(() => {
        ReactTestRenderer.act(() => mounted.splice(0).forEach((renderer) => renderer.unmount()));
    });

    beforeEach(() => {
        jest.clearAllMocks();
        Object.defineProperty(require('react-native').Platform, 'OS', { configurable: true, value: 'android' });
        NativeModules.NvanLocationService = mockNvanLocationService;
        mockAuthState = { driver, isOnline: true, trackDriver: jest.fn() };
        check.mockResolvedValue(RESULTS.GRANTED);
        mockNvanLocationService.getCurrentPosition.mockResolvedValue({ coords: { latitude: 1, longitude: 2 } });
    });

    test('requires a driver, online state, and granted permission', () => {
        expect(isLocationTrackingAllowed({ driver, isOnline: true, permissionStatus: RESULTS.GRANTED })).toBe(true);
        expect(isLocationTrackingAllowed({ driver: null, isOnline: true, permissionStatus: RESULTS.GRANTED })).toBe(false);
        expect(isLocationTrackingAllowed({ driver, isOnline: false, permissionStatus: RESULTS.GRANTED })).toBe(false);
        expect(isLocationTrackingAllowed({ driver, isOnline: true, permissionStatus: RESULTS.DENIED })).toBe(false);
    });

    test('starts native foreground location service only for an authenticated online driver with permission', async () => {
        await ReactTestRenderer.act(async () => {
            mount();
        });

        expect(mockNvanLocationService.startTracking).toHaveBeenCalled();
    });

    test('does not initialize tracking when permission is denied', async () => {
        check.mockResolvedValue(RESULTS.DENIED);

        await ReactTestRenderer.act(async () => {
            mount();
        });

        expect(mockNvanLocationService.startTracking).not.toHaveBeenCalled();
        expect(mockNvanLocationService.stopTracking).toHaveBeenCalled();
    });

    test('stops native foreground location service when the driver goes offline or logs out', async () => {
        let renderer;
        await ReactTestRenderer.act(async () => {
            renderer = mount();
        });

        jest.clearAllMocks();
        mockAuthState = { ...mockAuthState, isOnline: false };
        await ReactTestRenderer.act(async () => {
            renderer.update(renderProvider());
        });

        expect(mockNvanLocationService.stopTracking).toHaveBeenCalled();

        jest.clearAllMocks();
        mockAuthState = { ...mockAuthState, driver: null };
        await ReactTestRenderer.act(async () => {
            renderer.update(renderProvider());
        });

        expect(mockNvanLocationService.stopTracking).toHaveBeenCalled();
    });
});
