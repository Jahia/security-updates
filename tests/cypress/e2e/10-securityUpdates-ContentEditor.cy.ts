import {addNode, deleteNode} from '@jahia/cypress';
import {BANNER, ensureFixtureReport, openAppPage, provision, readBanner, until, waitForBannerDecision} from '../utils/securityUpdates';

/**
 * The banner and jContent's content editor in advanced mode (full screen). jContent lowers the z-index of that dialog
 * to 1031 (ContentEditorModal.scss), under the other dialogs (1300): a banner above it hid the editor's header, and
 * its Save button. The banner now sits under it, and is hidden while a Material UI modal sets aria-hidden on it.
 */
describe('Security updates: banner and the content editor in advanced mode', () => {
    const PARENT = '/sites/systemsite/contents';
    const NAME = 'security-updates-e2e-text';
    const SAVE = '[data-sel-role="submitSave"]';
    const ADVANCED_MODE = '[data-sel-role="advancedMode"]';
    // The close button of the full-screen editor header (jContent EditPanelHeader, action "backButton").
    const CLOSE = '[data-sel-role="backButton"]';
    const JCONTENT = '/jahia/jcontent/systemsite/en/content-folders/contents';
    let uuid: string;

    /** Opens the editor as the page builder does on a double-click (compact), then switches to advanced mode. */
    const openEditorInAdvancedMode = (): void => {
        cy.window().its('CE_API.edit').should('be.a', 'function');
        cy.window().then(win => {
            (win as unknown as {CE_API: {edit: (options: object) => void}}).CE_API.edit({
                uuid, site: 'systemsite', lang: 'en', uilang: 'en', isFullscreen: false, configName: 'gwtedit'
            });
        });
        cy.get(ADVANCED_MODE, {timeout: 30000}).should('be.visible').click();
        cy.get(SAVE, {timeout: 30000}).should('be.visible');
    };

    /** The Save button is the topmost element at its centre: nothing covers it. */
    const expectSaveNotCovered = (): void => {
        cy.get(SAVE).then($save => {
            const rect = $save[0].getBoundingClientRect();
            const top = $save[0].ownerDocument.elementFromPoint(rect.left + (rect.width / 2), rect.top + (rect.height / 2));
            expect($save[0].contains(top), `topmost element at the Save button: ${top?.outerHTML.slice(0, 120)}`).to.equal(true);
        });
    };

    /** Nothing was changed, so the editor closes without a confirmation. */
    const closeEditor = (): void => {
        cy.get(CLOSE).click();
        cy.get(SAVE, {timeout: 30000}).should('not.exist');
    };

    before(() => {
        cy.apolloClient();
        // Self-contained: the fixture store, whatever the previous spec left.
        provision('banner-defaults.yml');
        addNode({
            parentPathOrId: PARENT,
            primaryNodeType: 'jnt:text',
            name: NAME,
            properties: [{name: 'text', value: 'Security updates banner test', language: 'en'}]
        }).then(result => {
            uuid = result.data.jcr.addNode.uuid;
        });
    });

    beforeEach(() => {
        cy.apolloClient();
        ensureFixtureReport();
    });

    after(() => {
        cy.apolloClient();
        deleteNode(`${PARENT}/${NAME}`);
        provision('restore-defaults.yml');
    });

    [
        {fixture: 'banner-defaults.yml', position: 'TOP'},
        {fixture: 'banner-position-top-right.yml', position: 'TOP_RIGHT'}
    ].forEach(({fixture, position}) => {
        it(`${position}: the banner hides while the editor is open, and the Save button is not covered`, () => {
            provision(fixture);
            until(readBanner, {visible: true, position}, fixture);
            cy.login();
            openAppPage(JCONTENT);
            cy.get(BANNER, {timeout: 30000}).should('be.visible');

            openEditorInAdvancedMode();

            cy.get(BANNER).should('have.attr', 'aria-hidden', 'true');
            // The computed style, not Cypress's visibility: a box can be clear of the Save button and still shown.
            cy.get(BANNER).should($banner => {
                expect(getComputedStyle($banner[0]).visibility, 'banner visibility').to.equal('hidden');
            });
            expectSaveNotCovered();

            closeEditor();
            cy.get(BANNER).should('not.have.attr', 'aria-hidden');
            cy.get(BANNER).should('be.visible');
        });
    });

    it('a banner that appears while the editor is open stays under it', () => {
        provision('banner-disabled.yml');
        until(readBanner, {visible: false}, 'banner-disabled.yml');
        cy.login();
        openAppPage(JCONTENT);
        cy.get(BANNER).should('not.exist');

        openEditorInAdvancedMode();

        // Material UI hid the body children when the dialog opened: a banner added now has no aria-hidden.
        provision('banner-defaults.yml');
        until(readBanner, {visible: true, position: 'TOP'}, 'banner-defaults.yml');
        cy.window().then(win => win.dispatchEvent(new Event('security-updates:changed')));
        waitForBannerDecision();
        cy.get(BANNER, {timeout: 30000}).should('exist').and('not.have.attr', 'aria-hidden');
        expectSaveNotCovered();

        closeEditor();
    });
});
