import React, { createContext, useState, useEffect, useCallback, useContext, useMemo } from 'react';
import { AppState, DeviceEventEmitter, NativeModules, Platform } from 'react-native';
import { check, PERMISSIONS, RESULTS } from 'react-native-permissions';
import { Place, Point } from '@fleetbase/sdk';
import { isEmpty } from '../utils';
import { useAuth } from './AuthContext';
import useStorage from '../hooks/use-storage';
import useFleetbase from '../hooks/use-fleetbase';
import { getOrCreateDeviceUid } from '../v3/device/deviceControl';

const LocationContext = createContext({
    location: null,
    isTracking: false,
    startTracking: () => {},
    stopTracking: () => {},
    hasLocationPermission: false,
    permissionStatus: undefined,
    refreshPermissionStatus: async () => {},
});

const getLocationPermission = () => (Platform.OS === 'ios' ? PERMISSIONS.IOS.LOCATION_WHEN_IN_USE : PERMISSIONS.ANDROID.ACCESS_FINE_LOCATION);

export const isLocationTrackingAllowed = ({ driver, isOnline, permissionStatus }) => Boolean(driver && isOnline && permissionStatus === RESULTS.GRANTED);

export const LocationProvider = ({ children }) => {
    const { isOnline, driver, trackDriver } = useAuth();
    const { adapter } = useFleetbase();
    const [authToken] = useStorage('_driver_token');
    const [location, setLocation] = useStorage(`${driver?.id ?? 'anon'}_location`, {});
    const [isTracking, setIsTracking] = useState(false);
    const [permissionStatus, setPermissionStatus] = useState(Platform.OS === 'web' ? RESULTS.GRANTED : RESULTS.DENIED);
    const canTrackLocation = isLocationTrackingAllowed({ driver, isOnline, permissionStatus });
    const hasStoredLocation = !isEmpty(location);

    // Read the location permission again; also used after the app itself asked for it (Android's prompt does not background the app).
    const refreshPermissionStatus = useCallback(async () => {
        if (Platform.OS === 'web') return;
        try {
            setPermissionStatus(await check(getLocationPermission()));
        } catch {
            // Leave the last known state.
        }
    }, []);

    // Keep native tracking synchronized with permission changes made in Settings.
    useEffect(() => {
        if (Platform.OS === 'web') return;

        refreshPermissionStatus();
        const subscription = AppState.addEventListener('change', (nextState) => {
            if (nextState === 'active') {
                refreshPermissionStatus();
            }
        });

        return () => {
            subscription.remove();
        };
    }, [refreshPermissionStatus]);

    const getNativePosition = useCallback(() => {
        if (Platform.OS === 'web') {
            return new Promise((resolve, reject) => {
                if (typeof navigator === 'undefined' || !navigator.geolocation) {
                    reject(new Error('Geolocation unavailable'));
                    return;
                }
                navigator.geolocation.getCurrentPosition(
                    (pos) => resolve({ coords: pos.coords, timestamp: new Date(pos.timestamp).toISOString() }),
                    (err) => reject(err),
                    { enableHighAccuracy: true, timeout: 15000, maximumAge: 10000 }
                );
            });
        }
        if (!NativeModules.NvanLocationService?.getCurrentPosition) {
            return Promise.reject(new Error('NvanLocationService unavailable'));
        }
        return NativeModules.NvanLocationService.getCurrentPosition();
    }, []);

    // Manually track location
    const trackLocation = useCallback(async () => {
        if (!canTrackLocation) return;

        try {
            const nextLocation = await getNativePosition();
            setLocation(nextLocation);
            if (nextLocation?.coords) {
                trackDriver(nextLocation.coords);
            }
        } catch (error) {
            console.warn('Error attempting to track and update location:', error);
        }
    }, [canTrackLocation, getNativePosition, trackDriver, setLocation]);

    // Get the drivers location as a Place
    const getDriverLocationAsPlace = useCallback(
        (attributes = {}) => {
            const { coords } = location;

            return new Place(
                {
                    id: 'driver',
                    name: 'Driver Location',
                    street1: 'Driver Location',
                    location: new Point(coords.latitude, coords.longitude),
                    ...attributes,
                },
                adapter
            );
        },
        [location, adapter]
    );

    // Native foreground location service config.
    const getNativeConfig = useCallback(() => {
        if (!adapter || !driver?.id || !authToken) return null;

        return {
            host: adapter.host,
            namespace: adapter.namespace || 'v1',
            driverId: String(driver.id),
            deviceUid: getOrCreateDeviceUid() || '',
            token: String(authToken),
        };
    }, [adapter, driver?.id, authToken]);

    // Callback to handle location updates.
    const onLocation = useCallback(
        (nextLocation) => {
            setLocation(nextLocation);
        },
        [setLocation]
    );

    // Function to start tracking.
    const startTracking = useCallback(() => {
        if (!canTrackLocation) return;

        if (Platform.OS === 'web') {
            setIsTracking(true);
            return;
        }

        const nativeConfig = getNativeConfig();
        if (!NativeModules.NvanLocationService?.startTracking) {
            return;
        }

        NativeModules.NvanLocationService.startTracking(nativeConfig)
            .then(() => {
                setIsTracking(true);
                console.log('[NvanLocation] Foreground tracking started');
            })
            .catch((error) => console.warn('[NvanLocation] start failed:', error));
    }, [canTrackLocation, getNativeConfig]);

    // Function to stop tracking.
    const stopTracking = useCallback(() => {
        if (Platform.OS === 'web') {
            setIsTracking(false);
            return;
        }

        if (!NativeModules.NvanLocationService?.stopTracking) {
            setIsTracking(false);
            return;
        }

        NativeModules.NvanLocationService.stopTracking()
            .then(() => {
                setIsTracking(false);
                console.log('[NvanLocation] Foreground tracking stopped');
            })
            .catch((error) => console.warn('[NvanLocation] stop failed:', error));
    }, []);

    useEffect(() => {
        if (!canTrackLocation) {
            stopTracking();
            return;
        }

        startTracking();

        const nativeConfig = getNativeConfig();
        if (Platform.OS !== 'web' && nativeConfig && NativeModules.NvanLocationService?.updateConfig) {
            NativeModules.NvanLocationService.updateConfig(nativeConfig).catch(() => {});
        }

        const subscription =
            Platform.OS !== 'web' ? DeviceEventEmitter.addListener('nvanLocation', onLocation) : null;

        // Clean up the listener when unmounting.
        return () => {
            subscription?.remove?.();
        };
    }, [canTrackLocation, onLocation, getNativeConfig, startTracking, stopTracking]);

    /*
     * With the app open and the driver online, report the position every minute. The
     * operating system decides when background fetch runs (every fifteen minutes at best), and
     * movement-based recording says nothing while the vehicle is parked, so on their own they
     * leave the server's copy of a waiting driver's position many minutes old.
     */
    useEffect(() => {
        if (!canTrackLocation || Platform.OS === 'web') return;

        const timer = setInterval(() => {
            if (AppState.currentState === 'active') {
                trackLocation();
            }
        }, 60000);

        return () => clearInterval(timer);
    }, [canTrackLocation, trackLocation]);

    // Fetch initial position if none stored yet.
    useEffect(() => {
        if (!canTrackLocation) {
            return;
        }

        if (!hasStoredLocation && driver) {
            trackLocation();
        }
    }, [canTrackLocation, driver, hasStoredLocation, trackLocation]);

    // Memoize the context value to prevent unnecessary re-renders.
    const value = useMemo(
        () => ({
            location,
            isTracking,
            startTracking,
            stopTracking,
            getDriverLocationAsPlace,
            trackLocation,
            // Whether the location permission is granted, and a way to read it again after asking.
            hasLocationPermission: permissionStatus === RESULTS.GRANTED || permissionStatus === RESULTS.LIMITED,
            permissionStatus,
            refreshPermissionStatus,
        }),
        [location, isTracking, startTracking, stopTracking, getDriverLocationAsPlace, trackLocation, permissionStatus, refreshPermissionStatus]
    );

    return <LocationContext.Provider value={value}>{children}</LocationContext.Provider>;
};

// Custom hook to use the LocationContext.
export const useLocation = () => {
    const context = useContext(LocationContext);
    if (context === undefined) {
        throw new Error('useLocation must be used within a LocationProvider');
    }
    return context;
};
