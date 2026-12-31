import assert from 'node:assert/strict';
import { readFileSync, writeFileSync } from 'node:fs';
import * as path from 'node:path';
import * as vscode from 'vscode';
import type { AgentDiffReviewApi } from '../extension';

async function waitFor(predicate: () => boolean, timeoutMs = 6000): Promise<boolean> {
  const deadline = Date.now() + timeoutMs;
  while (Date.now() < deadline) {
    if (predicate()) {
      return true;
    }
    await new Promise((resolve) => setTimeout(resolve, 100));
  }
  return predicate();
}

/**
 * Runs inside a real VS Code Extension Host launched with --extensionTestsPath.
 * Not part of the Node unit-test glob.
 */
export async function run(): Promise<void> {
  const folder = vscode.workspace.workspaceFolders?.[0];
  assert.ok(folder, 'integration test requires an open workspace folder');
  const extension = vscode.extensions.getExtension<AgentDiffReviewApi>('wfuing.agent-diff-review');
  assert.ok(extension, 'Agent Diff Review extension should be discoverable');
  const api = await extension.activate();
  assert.ok(api.getService(), 'extension should create a review service for the workspace');

  const commands = await vscode.commands.getCommands(true);
  for (const command of [
    'agentDiffReview.acceptHunk',
    'agentDiffReview.rejectHunk',
    'agentDiffReview.acceptFile',
    'agentDiffReview.rejectFile',
    'agentDiffReview.acceptAll',
    'agentDiffReview.rejectAll',
    'agentDiffReview.syncGit',
    'agentDiffReview.checkpoint',
    'agentDiffReview.openDiff'
  ]) {
    assert.ok(commands.includes(command), `missing command ${command}`);
  }

  const root = folder.uri.fsPath;
  const filePath = path.join(root, 'IntegrationDemo.java');
  const original = 'line-1\nline-2\nline-3\nline-4\nline-5\n';
  const modified = 'line-1\nCHANGED-2\nline-3\nCHANGED-4\nline-5\n';
  writeFileSync(filePath, original, 'utf8');
  const document = await vscode.workspace.openTextDocument(vscode.Uri.file(filePath));
  const editor = await vscode.window.showTextDocument(document);
  assert.ok(editor);

  const service = api.getService();
  assert.ok(service);
  // Opening the document captures its baseline. Git fallback is only used when a repository
  // exists, so the untracked integration file uses its initial content as baseline.
  assert.ok(await waitFor(() => service.getBaseline(filePath) === original), 'baseline was not captured on open');

  // Write from outside the editor, simulating Codex / Claude Code writing to disk.
  writeFileSync(filePath, modified, 'utf8');
  const detectedByWatcher = await waitFor(() => service.getStateForPath(filePath) !== undefined, 5000);
  if (!detectedByWatcher) {
    // Some CI environments disable file watchers; explicit Refresh must still pick it up.
    await vscode.commands.executeCommand('agentDiffReview.refresh');
  }
  assert.ok(await waitFor(() => service.getStateForPath(filePath) !== undefined), 'external write was not detected');
  assert.equal(detectedByWatcher, true, 'VS Code FileSystemWatcher should detect the external write');

  let state = service.getStateForPath(filePath);
  assert.ok(state);
  assert.equal(state.hunks.length, 2);
  assert.equal(state.changeKind, 'modified');

  const lenses = await vscode.commands.executeCommand<vscode.CodeLens[]>(
    'vscode.executeCodeLensProvider',
    document.uri
  );
  assert.ok(Array.isArray(lenses));
  assert.ok(
    lenses.some((lens) => lens.command?.command === 'agentDiffReview.acceptHunk'),
    'Accept CodeLens should be contributed for a pending file'
  );
  assert.ok(
    lenses.some((lens) => lens.command?.command === 'agentDiffReview.rejectHunk'),
    'Reject CodeLens should be contributed for a pending file'
  );

  await vscode.commands.executeCommand('agentDiffReview.acceptHunk', filePath, state.hunks[0].index);
  state = service.getStateForPath(filePath);
  assert.ok(state);
  assert.equal(state.baselineContent, 'line-1\nCHANGED-2\nline-3\nline-4\nline-5\n');
  assert.equal(readFileSync(filePath, 'utf8'), modified, 'Accept must not rewrite the working file');

  await vscode.commands.executeCommand('agentDiffReview.rejectFile', filePath);
  assert.ok(await waitFor(() => service.getStateForPath(filePath) === undefined), 'reject file should clear pending state');
  assert.equal(
    readFileSync(filePath, 'utf8'),
    'line-1\nCHANGED-2\nline-3\nline-4\nline-5\n',
    'Reject should restore only the remaining hunk'
  );

  // Manual edits in the main editor (unsaved) should be reviewable: Confirm & Save persists the
  // draft and advances baseline; Cancel restores that accepted baseline.
  const manualEdit = 'line-1\nMANUAL-EDIT\nline-3\nline-4\nline-5\n';
  const manualDocument = await vscode.workspace.openTextDocument(vscode.Uri.file(filePath));
  const manualEditor = await vscode.window.showTextDocument(manualDocument);
  const fullRange = new vscode.Range(
    manualDocument.positionAt(0),
    manualDocument.positionAt(manualDocument.getText().length)
  );
  const edit = new vscode.WorkspaceEdit();
  edit.replace(manualDocument.uri, fullRange, manualEdit);
  assert.equal(await vscode.workspace.applyEdit(edit), true);
  assert.ok(manualEditor);
  assert.ok(await waitFor(() => service.getStateForPath(filePath)?.currentContent === manualEdit), 'draft edit should become pending');
  assert.equal(await vscode.commands.executeCommand('agentDiffReview.acceptFile', filePath), undefined);
  assert.ok(await waitFor(() => service.getStateForPath(filePath) === undefined), 'Confirm & Save should clear pending state');
  assert.equal(readFileSync(filePath, 'utf8'), manualEdit, 'Confirm & Save must persist the edited document');
  assert.equal(manualEditor.document.isDirty, false);

  const secondManualEdit = 'line-1\nMANUAL-REVERT\nline-3\nline-4\nline-5\n';
  const edit2 = new vscode.WorkspaceEdit();
  edit2.replace(manualDocument.uri, new vscode.Range(
    manualDocument.positionAt(0),
    manualDocument.positionAt(manualDocument.getText().length)
  ), secondManualEdit);
  assert.equal(await vscode.workspace.applyEdit(edit2), true);
  assert.ok(await waitFor(() => service.getStateForPath(filePath)?.currentContent === secondManualEdit), 'second draft edit should become pending');
  assert.equal(await vscode.commands.executeCommand('agentDiffReview.rejectFile', filePath), undefined);
  assert.ok(await waitFor(() => service.getStateForPath(filePath) === undefined), 'Cancel should clear pending state');
  assert.equal(readFileSync(filePath, 'utf8'), manualEdit, 'Cancel must restore the accepted baseline');

  // Master switch: disabling must tear down the review service, hide editor actions and make
  // mutating commands/watchers harmless. Re-enabling must recreate the service.
  const toggleEdit = 'line-1\nWHILE-TOGGLING\nline-3\nline-4\nline-5\n';
  writeFileSync(filePath, toggleEdit, 'utf8');
  assert.ok(await waitFor(() => service.getStateForPath(filePath) !== undefined), 'pre-toggle edit should be pending');
  await vscode.commands.executeCommand('agentDiffReview.toggleEnabled');
  assert.ok(await waitFor(() => api.getService() === undefined), 'master switch off should dispose the review service');
  const disabledLenses = await vscode.commands.executeCommand<vscode.CodeLens[]>(
    'vscode.executeCodeLensProvider',
    manualDocument.uri
  );
  assert.equal(
    (disabledLenses ?? []).some((lens) => lens.command?.command === 'agentDiffReview.acceptHunk'),
    false,
    'disabled plugin must not contribute editor actions'
  );
  await vscode.commands.executeCommand('agentDiffReview.acceptFile', filePath);
  assert.equal(readFileSync(filePath, 'utf8'), toggleEdit, 'disabled plugin commands must be harmless');
  await vscode.commands.executeCommand('agentDiffReview.toggleEnabled');
  assert.ok(await waitFor(() => api.getService() !== undefined), 're-enable should recreate the review service');
  console.log('AGENT_DIFF_REVIEW_INTEGRATION_OK');
}
