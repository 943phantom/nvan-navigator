import { isLoginLinkUrl, parseLoginLink } from '../src/v3/connection/instanceLink';

describe('DriverLoginLink deep-link parser', () => {
    it('detects and parses valid flbnavigator://login links', () => {
        const url = 'flbnavigator://login?host=https%3A%2F%2Fapi-fleetos.9er.me&token=nvl_abc123';
        expect(isLoginLinkUrl(url)).toBe(true);
        expect(parseLoginLink(url)).toEqual({
            host: 'https://api-fleetos.9er.me',
            token: 'nvl_abc123',
        });
    });

    it('rejects non-login or missing-token URLs', () => {
        expect(isLoginLinkUrl('flbnavigator://configure?host=https://api-fleetos.9er.me')).toBe(false);
        expect(parseLoginLink('flbnavigator://login?host=https://api-fleetos.9er.me')).toBeNull();
        expect(parseLoginLink(null)).toBeNull();
    });
});
