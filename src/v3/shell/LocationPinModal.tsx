import React, { useEffect, useState } from 'react';
import { Modal, Pressable, StyleSheet, Text, TextInput, View } from 'react-native';

export interface LocationPinModalProps {
    visible: boolean;
    error?: string | null;
    isBusy?: boolean;
    title?: string;
    subtitle?: string;
    confirmLabel?: string;
    onCancel: () => void;
    onSubmit: (pin: string) => void;
}

export function LocationPinModal({
    visible,
    error,
    isBusy = false,
    title = 'Office Location-Off Code Required',
    subtitle = 'Enter the 4–6 digit Location-Off Code from Fleet Office before turning off or pausing your location.',
    confirmLabel = 'Verify & Continue',
    onCancel,
    onSubmit,
}: LocationPinModalProps): React.JSX.Element {
    const [pin, setPin] = useState('');

    useEffect(() => {
        if (!visible) {
            setPin('');
        }
    }, [visible]);

    const handleSubmit = () => {
        if (!pin.trim() || isBusy) return;
        onSubmit(pin.trim());
    };

    return (
        <Modal visible={visible} transparent animationType="fade" onRequestClose={onCancel}>
            <View style={styles.backdrop}>
                <View style={styles.card}>
                    <Text style={styles.title}>{title}</Text>
                    <Text style={styles.subtitle}>{subtitle}</Text>
                    <TextInput
                        value={pin}
                        onChangeText={setPin}
                        keyboardType="number-pad"
                        secureTextEntry
                        maxLength={6}
                        placeholder="Enter Office Code"
                        placeholderTextColor="#71717a"
                        style={styles.input}
                        autoFocus
                    />
                    {error ? <Text style={styles.error}>{error}</Text> : null}
                    <View style={styles.actions}>
                        <Pressable onPress={onCancel} disabled={isBusy} style={[styles.button, styles.cancelBtn]}>
                            <Text style={styles.cancelText}>Cancel</Text>
                        </Pressable>
                        <Pressable onPress={handleSubmit} disabled={isBusy || !pin.trim()} style={[styles.button, styles.confirmBtn]}>
                            <Text style={styles.confirmText}>{isBusy ? 'Verifying...' : confirmLabel}</Text>
                        </Pressable>
                    </View>
                </View>
            </View>
        </Modal>
    );
}

const styles = StyleSheet.create({
    backdrop: {
        flex: 1,
        backgroundColor: 'rgba(0, 0, 0, 0.72)',
        justifyContent: 'center',
        alignItems: 'center',
        padding: 20,
    },
    card: {
        width: '100%',
        maxWidth: 380,
        backgroundColor: '#18181b',
        borderRadius: 14,
        borderWidth: 1,
        borderColor: '#27272a',
        padding: 20,
        gap: 12,
    },
    title: {
        color: '#ffffff',
        fontSize: 16,
        fontWeight: '700',
    },
    subtitle: {
        color: '#a1a1aa',
        fontSize: 13,
        lineHeight: 18,
    },
    input: {
        backgroundColor: '#09090b',
        borderWidth: 1,
        borderColor: '#3f3f46',
        borderRadius: 10,
        paddingHorizontal: 14,
        paddingVertical: 12,
        color: '#ffffff',
        fontSize: 18,
        letterSpacing: 6,
        textAlign: 'center',
    },
    error: {
        color: '#fb7185',
        fontSize: 12,
    },
    actions: {
        flexDirection: 'row',
        justifyContent: 'flex-end',
        gap: 10,
        marginTop: 4,
    },
    button: {
        borderRadius: 10,
        paddingHorizontal: 16,
        paddingVertical: 10,
    },
    cancelBtn: {
        backgroundColor: '#27272a',
    },
    confirmBtn: {
        backgroundColor: '#2563eb',
    },
    cancelText: {
        color: '#e4e4e7',
        fontSize: 13,
        fontWeight: '600',
    },
    confirmText: {
        color: '#ffffff',
        fontSize: 13,
        fontWeight: '600',
    },
});
