import {vi} from 'vitest';
import {render, screen} from '@testing-library/react';
import {PageTabs} from '../PageTabs';

// Moonstone 2.11 (Jahia 8.2.2.0): Tab is a plain div and TabItem a plain button, both spreading their props, with no
// tablist or tab role and no aria-selected (Moonstone 2.21 and later add them).
vi.mock('@jahia/moonstone', async () => ({
    ...await vi.importActual('../../__mocks__/jahiaMoonstone'),
    Tab: ({children, ...rest}) => <div {...rest}>{children}</div>,
    TabItem: ({label, isSelected, size, ...rest}) => <button type="button" {...rest}><span>{label}</span></button>
}));

describe('PageTabs on a Moonstone that sets no tab semantics', () => {
    it('still exposes a tab list whose selected tab is announced', () => {
        render(<PageTabs selected="settings" onSelect={vi.fn()}/>);

        const tablist = screen.getByRole('tablist', {name: 'page.tabs.label'});
        expect(tablist).toBeInTheDocument();
        expect(screen.getByRole('tab', {name: 'page.tabs.results'})).toHaveAttribute('aria-selected', 'false');
        expect(screen.getByRole('tab', {name: 'page.tabs.settings'})).toHaveAttribute('aria-selected', 'true');
    });
});
