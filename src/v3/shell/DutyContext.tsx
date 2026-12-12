/**
 * Duty state — off / on / break.
 *
 * Replaces the v2 binary online `Switch`, which conflated "reachable by
 * dispatch" with "working". The design's pill has three states.
 *
 * `POST drivers/{id}/toggle-online` covers off↔on. A break (on↔break) is the
 * driver staying online while new work waits: `POST drivers/{id}/break/start|end`,
 * held on the phone first (data/breakStore) so it runs with no signal. It is
 * offered only when the organisation lets drivers take breaks from the app
 * (`driver_breaks` in the Navigator settings); see shell/BreakDuty.
 */
import React, { createContext, useCallback, useContext, useEffect, useMemo, useRef, useState } from 'react';

export type DutyState = 'off' | 'on' | 'break';

export interface DutyContextValue {
    duty: DutyState;
    /** True while a transition is in flight. */
    isChanging: boolean;
    /** Whether the organisation lets drivers take a break from the app. */
    breakSupported: boolean;
    setDuty: (next: DutyState) => Promise<void>;
    error: Error | null;
    /** Optional guard to run before starting a break from outside DutyContext (e.g. Break stop). */
    guardStartBreak?: () => Promise<void>;
}

const DutyContext = createContext<DutyContextValue | null>(null);

export interface DutyProviderProps {
    children: React.ReactNode;
    /** Current online flag from the driver resource. */
    isOnline?: boolean;
    /** Wraps AuthContext.toggleOnline. Injected so the shell stays testable. */
    onToggleOnline?: (online: boolean) => Promise<unknown>;
    /** Whether a break can be taken (shell/BreakDuty reads it from the organisation's settings). */
    breakSupported?: boolean;
    /** A break is running (held on the phone). */
    onBreak?: boolean;
    /** Optional guard invoked before starting a break (e.g. office-only Location-Off Code). */
    onBeforeStartBreak?: () => Promise<void>;
    /** Start and end a break; supplied with `breakSupported`. */
    onStartBreak?: () => Promise<unknown>;
    onEndBreak?: () => Promise<unknown>;
}

export function DutyProvider({ children, isOnline = false, onToggleOnline, breakSupported = false, onBreak = false, onBeforeStartBreak, onStartBreak, onEndBreak }: DutyProviderProps) {
    const [duty, setLocalDuty] = useState<DutyState>(isOnline ? (onBreak ? 'break' : 'on') : 'off');
    const [isChanging, setIsChanging] = useState(false);
    // Set with the tap, so a second tap before the next render does not start a second change.
    const changing = useRef(false);
    const [error, setError] = useState<Error | null>(null);

    // The provider mounts before sign-in, so the driver's status arrives as a change.
    useEffect(() => {
        setLocalDuty(isOnline ? (onBreak ? 'break' : 'on') : 'off');
    }, [isOnline, onBreak]);

    const setDuty = useCallback(
        async (next: DutyState) => {
            if (next === 'break' && !breakSupported) {
                setError(new Error('Break is not available for this organisation yet.'));
                return;
            }

            if (changing.current) return;
            changing.current = true;
            const previous = duty;
            setError(null);
            setIsChanging(true);
            // Optimistic: the pill is the driver's primary feedback that the tap
            // registered. Rolled back below if the call fails.
            setLocalDuty(next);

            try {
                if (next === 'break') {
                    // Require office Location-Off Code (if configured) before entering break.
                    if (onBeforeStartBreak) await onBeforeStartBreak();
                    // A break is taken while online; offline, going on a break goes online first.
                    if (previous === 'off' && onToggleOnline) await onToggleOnline(true);
                    await onStartBreak?.();
                } else {
                    // Back to work, or off duty: the break ends first.
                    if (previous === 'break') await onEndBreak?.();
                    if (onToggleOnline && !(previous === 'break' && next === 'on')) await onToggleOnline(next === 'on');
                }
            } catch (err) {
                setLocalDuty(previous);
                setError(err as Error);
            } finally {
                changing.current = false;
                setIsChanging(false);
            }
        },
        [duty, breakSupported, onToggleOnline, onBeforeStartBreak, onStartBreak, onEndBreak]
    );

    const value = useMemo<DutyContextValue>(
        () => ({ duty, isChanging, breakSupported, setDuty, error, guardStartBreak: onBeforeStartBreak }),
        [duty, isChanging, breakSupported, setDuty, error, onBeforeStartBreak]
    );

    return <DutyContext.Provider value={value}>{children}</DutyContext.Provider>;
}

export function useDuty(): DutyContextValue {
    const ctx = useContext(DutyContext);
    if (!ctx) throw new Error('useDuty must be used within a DutyProvider');
    return ctx;
}

export function useOptionalBreakGuard(): (() => Promise<void>) | undefined {
    return useContext(DutyContext)?.guardStartBreak;
}
