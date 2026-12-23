import {vi} from 'vitest';
import {fireEvent, render, screen, within} from '@testing-library/react';
import {axe} from 'jest-axe';
import {NativeResetDialog} from '../ResetDialog';

/**
 * The fallback of the reset confirmation for Jahia versions whose Moonstone has no Modal (Moonstone 2.11 in Jahia
 * 8.2.2.0): a native modal <dialog>. jsdom has no showModal(), so the tests give it one that opens the dialog, as a
 * browser does, and records the call.
 */
describe('NativeResetDialog', () => {
    const proto = window.HTMLDialogElement.prototype;
    const saved = {showModal: proto.showModal, close: proto.close};

    beforeEach(() => {
        proto.showModal = vi.fn(function () {
            this.setAttribute('open', '');
        });
        proto.close = vi.fn(function () {
            this.removeAttribute('open');
        });
    });

    afterEach(() => {
        proto.showModal = saved.showModal;
        proto.close = saved.close;
    });

    const renderDialog = (isOpen, handlers = {}) => {
        const onCancel = handlers.onCancel || vi.fn();
        const onConfirm = handlers.onConfirm || vi.fn();
        const result = render(<NativeResetDialog isOpen={isOpen} onCancel={onCancel} onConfirm={onConfirm}/>);
        return {...result, onCancel, onConfirm};
    };

    it('is not shown while closed', () => {
        renderDialog(false);

        expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
        expect(proto.showModal).not.toHaveBeenCalled();
    });

    it('opens as a modal dialog, named by its title and described by its text, Cancel first and focused', async () => {
        const {container} = renderDialog(true);

        expect(proto.showModal).toHaveBeenCalledTimes(1);
        const dialog = screen.getByRole('dialog', {name: 'settings.resetConfirm.title'});
        expect(dialog).toHaveAccessibleDescription('settings.resetConfirm.body');
        const buttons = within(dialog).getAllByRole('button');
        expect(buttons.map(button => button.textContent)).toEqual(['settings.resetConfirm.cancel', 'settings.resetConfirm.confirm']);
        expect(buttons[0]).toHaveFocus();
        expect(await axe(container)).toHaveNoViolations();
    });

    it('cancels on Escape (the cancel event of the dialog), and keeps the dialog for React to close', () => {
        const {onCancel} = renderDialog(true);
        const dialog = screen.getByRole('dialog');

        const event = new Event('cancel', {cancelable: true});
        dialog.dispatchEvent(event);

        expect(onCancel).toHaveBeenCalledTimes(1);
        expect(event.defaultPrevented).toBe(true);
    });

    it('cancels on a click outside its content (on the backdrop), not on a click inside', () => {
        const {onCancel} = renderDialog(true);
        const dialog = screen.getByRole('dialog');

        fireEvent.click(within(dialog).getByText('settings.resetConfirm.body'));
        expect(onCancel).not.toHaveBeenCalled();

        fireEvent.click(dialog);
        expect(onCancel).toHaveBeenCalledTimes(1);
    });

    it('calls each handler from its button', () => {
        const {onCancel, onConfirm} = renderDialog(true);
        const dialog = screen.getByRole('dialog');

        fireEvent.click(within(dialog).getByRole('button', {name: 'settings.resetConfirm.cancel'}));
        fireEvent.click(within(dialog).getByRole('button', {name: 'settings.resetConfirm.confirm'}));

        expect(onCancel).toHaveBeenCalledTimes(1);
        expect(onConfirm).toHaveBeenCalledTimes(1);
    });

    it('closes when isOpen turns false, and gives the focus back to the element that had it', () => {
        const opener = document.createElement('button');
        document.body.appendChild(opener);
        opener.focus();
        const {rerender, onCancel, onConfirm} = renderDialog(true);

        rerender(<NativeResetDialog isOpen={false} onCancel={onCancel} onConfirm={onConfirm}/>);

        expect(proto.close).toHaveBeenCalledTimes(1);
        expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
        expect(opener).toHaveFocus();
        opener.remove();
    });

    it('still opens where the browser has no showModal(), as a plain open dialog', () => {
        delete proto.showModal;
        delete proto.close;

        renderDialog(true);

        expect(screen.getByRole('dialog', {name: 'settings.resetConfirm.title'})).toBeInTheDocument();
    });
});

describe('ResetDialog', () => {
    afterEach(() => {
        vi.resetModules();
        vi.doUnmock('@jahia/moonstone');
    });

    it('uses the Moonstone Modal when the Moonstone of Jahia has one (Jahia 8.2.3 and later)', async () => {
        const {ResetDialog} = await import('../ResetDialog');

        render(<ResetDialog isOpen onCancel={vi.fn()} onConfirm={vi.fn()}/>);

        expect(screen.getByRole('dialog')).toHaveAttribute('data-moonstone', 'Modal');
    });

    it('falls back to the native dialog when the Moonstone of Jahia has no Modal (Moonstone 2.11, Jahia 8.2.2)', async () => {
        vi.resetModules();
        vi.doMock('@jahia/moonstone', async () => ({
            ...await vi.importActual('../../__mocks__/jahiaMoonstone'),
            Modal: undefined,
            ModalHeader: undefined,
            ModalBody: undefined,
            ModalFooter: undefined
        }));
        const {ResetDialog, NativeResetDialog: native} = await import('../ResetDialog');

        expect(ResetDialog).toBe(native);
    });
});
