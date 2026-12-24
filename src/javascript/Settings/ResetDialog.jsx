import {useEffect, useRef} from 'react';
import PropTypes from 'prop-types';
import {useTranslation} from 'react-i18next';
import {Button, Modal, ModalBody, ModalFooter, ModalHeader, Typography} from '@jahia/moonstone';
import styles from './SettingsForm.module.scss';
import {NS} from '../common/constants';

const TITLE_ID = 'security-updates-reset-title';
const BODY_ID = 'security-updates-reset-body';

/**
 * Confirmation of "Reset to defaults" (it cannot be undone), in a Moonstone Modal: focus kept inside, Escape and a
 * click outside cancel. Moonstone names the modal after itself, so the name is set to the header here, and the body
 * text describes it. Cancel comes first: the Modal focuses the first tabbable element when it opens (Floating UI's
 * initialFocus 0), so the safe action has the focus, and the destructive one, in the danger colour, comes second in
 * the tab order and on screen (ModalFooter keeps the DOM order, aligned to the end).
 */
const MoonstoneResetDialog = ({isOpen, onCancel, onConfirm}) => {
    const {t} = useTranslation(NS);
    return (
        <Modal isOpen={isOpen} size="small" aria-labelledby={TITLE_ID} aria-describedby={BODY_ID} onOpenChange={open => !open && onCancel()}>
            <div className={styles.dialog}>
                <ModalHeader id={TITLE_ID} title={t('settings.resetConfirm.title')}/>
                <ModalBody>
                    <Typography id={BODY_ID}>{t('settings.resetConfirm.body')}</Typography>
                </ModalBody>
                <ModalFooter className={styles.dialogFooter}>
                    <Button size="big" variant="outlined" className={styles.target} label={t('settings.resetConfirm.cancel')} onClick={onCancel}/>
                    <Button size="big" color="danger" className={styles.target} label={t('settings.resetConfirm.confirm')} onClick={onConfirm}/>
                </ModalFooter>
            </div>
        </Modal>
    );
};

MoonstoneResetDialog.propTypes = {isOpen: PropTypes.bool.isRequired, onCancel: PropTypes.func.isRequired, onConfirm: PropTypes.func.isRequired};

/**
 * The same confirmation for a Jahia whose Moonstone has no Modal (Moonstone 2.11 of Jahia 8.2.2): a native modal
 * <dialog>. showModal() makes the rest of the page inert, keeps the focus inside, and fires "cancel" on Escape,
 * which only calls onCancel: React closes the dialog through isOpen. A click on the backdrop (the dialog element
 * itself, as its content fills it) cancels too. Cancel gets the focus when it opens, and the element that had the
 * focus gets it back when it closes.
 */
export const NativeResetDialog = ({isOpen, onCancel, onConfirm}) => {
    const {t} = useTranslation(NS);
    const dialogRef = useRef(null);
    const openerRef = useRef(null);
    const onCancelRef = useRef(onCancel);
    onCancelRef.current = onCancel;

    useEffect(() => {
        const dialog = dialogRef.current;
        const cancel = event => {
            event.preventDefault();
            onCancelRef.current();
        };

        dialog.addEventListener('cancel', cancel);
        return () => dialog.removeEventListener('cancel', cancel);
    }, []);

    useEffect(() => {
        const dialog = dialogRef.current;
        if (isOpen && !dialog.hasAttribute('open')) {
            openerRef.current = document.activeElement;
            if (typeof dialog.showModal === 'function') {
                dialog.showModal();
            } else {
                dialog.setAttribute('open', '');
            }

            // Cancel, the first button: the safe action
            dialog.querySelector('button')?.focus();
        } else if (!isOpen && dialog.hasAttribute('open')) {
            if (typeof dialog.close === 'function') {
                dialog.close();
            } else {
                dialog.removeAttribute('open');
            }

            const opener = openerRef.current;
            openerRef.current = null;
            if (opener && opener.isConnected && typeof opener.focus === 'function') {
                opener.focus();
            }
        }
    }, [isOpen]);

    return (
        // The dialog element is the backdrop target only: its content fills it, so a click on it is outside.
        <dialog
            ref={dialogRef}
            className={styles.nativeDialog}
            aria-labelledby={TITLE_ID}
            aria-describedby={BODY_ID}
            onClick={event => event.target === event.currentTarget && onCancel()}
        >
            <div className={styles.dialog}>
                <h2 id={TITLE_ID} className={styles.nativeDialogTitle}>{t('settings.resetConfirm.title')}</h2>
                <Typography id={BODY_ID}>{t('settings.resetConfirm.body')}</Typography>
                <div className={styles.nativeDialogFooter}>
                    <Button size="big" variant="outlined" className={styles.target} label={t('settings.resetConfirm.cancel')} onClick={onCancel}/>
                    <Button size="big" color="danger" className={styles.target} label={t('settings.resetConfirm.confirm')} onClick={onConfirm}/>
                </div>
            </div>
        </dialog>
    );
};

NativeResetDialog.propTypes = MoonstoneResetDialog.propTypes;

/**
 * The module uses the Moonstone of Jahia (shared, never bundled): a component it does not have is undefined at
 * runtime, and rendering it would break the whole page.
 */
export const ResetDialog = Modal && ModalHeader && ModalBody && ModalFooter ? MoonstoneResetDialog : NativeResetDialog;
