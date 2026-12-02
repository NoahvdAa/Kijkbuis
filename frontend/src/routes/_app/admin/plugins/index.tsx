import {createFileRoute, Link, useRouter} from '@tanstack/react-router';
import {type ChangeEvent, useRef, useState} from 'react';
import {api, errorMessage} from '#/lib/api';
import type {PluginDetails, PluginList} from '#/lib/types';
import {AdminSection, Badge, ErrorText, StatusLight} from '#/components/admin/AdminParts';
import {Button} from '#/components/Button';
import {ChannelLogo} from '#/components/ChannelLogo';

export const Route = createFileRoute('/_app/admin/plugins/')({
    loader: () => api<PluginList>('/api/plugins'),
    component: PluginsPage,
});

/**
 * Every plugin Kijkbuis found, and every one that's running. Turning them on or off, adding and deleting them takes
 * effect when Kijkbuis restarts, since a plugin can't be loaded or unloaded while it runs.
 */
function PluginsPage() {
    const {plugins, uploadsAllowed, safeMode} = Route.useLoaderData();
    const waiting = !safeMode && plugins.some(changesOnRestart);

    return <div className="grid gap-12">
        <AdminSection title={`Plugins · ${plugins.length}`}>
            {safeMode && <Notice>
                Kijkbuis started in safe mode, so no plugins are running. Restart it without KIJKBUIS_SAFE_MODE to start
                the ones that are on.
            </Notice>}
            {waiting && <Notice>Restart Kijkbuis to start and stop the plugins below as they're set.</Notice>}
            {plugins.length > 0
                ? <ul className="divide-y divide-line border-y border-line">
                    {plugins.map((plugin) => <li key={plugin.file ?? `removed/${plugin.id}`}>
                        <PluginRow plugin={plugin} safeMode={safeMode}/>
                    </li>)}
                </ul>
                : <p className="text-muted">There are no plugins.</p>}
        </AdminSection>

        <AdminSection title="Add a plugin">
            {uploadsAllowed
                ? <UploadForm/>
                : <p className="text-muted">
                    Put its jar in the plugins directory next to the config, and turn it on here. To upload plugins here
                    instead, set allow-uploads in the plugins section of the config.
                </p>}
        </AdminSection>
    </div>;
}

/**
 * @return whether restarting Kijkbuis starts or stops the plugin
 */
function changesOnRestart(plugin: PluginDetails): boolean {
    return plugin.removed || (plugin.running && !plugin.on) || (!plugin.running && plugin.on && plugin.problem === null);
}

function Notice({children}: { children: string }) {
    return <p role="status" className="border border-teletext-yellow/60 px-4 py-3 text-sm">{children}</p>;
}

function PluginRow({plugin, safeMode}: { plugin: PluginDetails, safeMode: boolean }) {
    const router = useRouter();
    const [busy, setBusy] = useState(false);
    const [error, setError] = useState<string | null>(null);
    const [deleting, setDeleting] = useState(false);
    const [deleteData, setDeleteData] = useState(false);
    const id = plugin.id;

    async function act(action: () => Promise<unknown>) {
        setBusy(true);
        setError(null);
        try {
            await action();
            await router.invalidate();
        } catch (actionError) {
            setError(errorMessage(actionError));
        } finally {
            setBusy(false);
        }
    }

    return <div className="flex flex-wrap gap-4 py-4 sm:flex-nowrap sm:px-2">
        {/* Plugins that aren't running are greyed out, but what can be done with them isn't */}
        <div className={`flex min-w-0 flex-1 gap-4 ${plugin.running ? '' : 'opacity-50'}`}>
            {/* Shows the plugin's initials when it has no icon */}
            <ChannelLogo channel={{name: plugin.name, logoUrl: plugin.iconUrl}} className="size-12 shrink-0"/>
            <div className="grid min-w-0 flex-1 content-start gap-1">
                <p className="flex flex-wrap items-center gap-x-3 gap-y-1">
                    <span className="font-medium">{plugin.name}</span>
                    {plugin.version && <span className="font-mono text-xs text-muted">{plugin.version}</span>}
                    {plugin.builtIn && <ul className="contents"><Badge>Built in</Badge></ul>}
                </p>
                {plugin.description && <p className="text-sm text-muted">{plugin.description}</p>}
                <p className="font-mono text-xs break-all text-muted">
                    {[plugin.id, plugin.apiVersion && `made for Kijkbuis ${plugin.apiVersion}`, plugin.file].filter(Boolean).join(' · ')}
                </p>
                {plugin.running && id !== null && plugin.pages.length > 0 &&
                    <p className="flex flex-wrap gap-x-4 gap-y-1 text-sm">
                        {plugin.pages.map((page) => <Link
                            key={page.id}
                            to="/admin/plugins/$plugin/$page"
                            params={{plugin: id, page: page.id}}
                            className="text-accent underline-offset-4 hover:underline focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-accent"
                        >
                            {page.title}
                        </Link>)}
                    </p>}
            </div>
        </div>

        <div className="grid w-full shrink-0 content-start justify-items-start gap-3 sm:w-56 sm:justify-items-end">
            <p className="flex items-center gap-2 text-sm">
                <StatusLight status={plugin.running ? 'ok' : plugin.problem ? 'error' : 'off'} label={plugin.running ? 'Running' : 'Not running'}/>
                <span>{status(plugin, safeMode)}</span>
            </p>
            {id !== null && !plugin.removed && <Switch
                on={plugin.on}
                label={`Start ${plugin.name} with Kijkbuis`}
                disabled={busy}
                onChange={(on) => act(() => api(`/api/plugins/${encodeURIComponent(id)}`, {method: 'PATCH', json: {on}}))}
            />}
            {id !== null && !plugin.builtIn && !plugin.removed && (deleting
                ? <div className="grid gap-2 sm:justify-items-end">
                    <label className={`flex items-center gap-2 text-sm ${plugin.running ? 'text-muted' : ''}`}>
                        <input type="checkbox" checked={deleteData} disabled={plugin.running}
                               onChange={(event) => setDeleteData(event.target.checked)} className="size-4 accent-accent"/>
                        Its data too
                    </label>
                    {plugin.running && <span className="text-xs text-muted">Only once it's off and Kijkbuis restarted</span>}
                    <span className="flex gap-2">
                        <Button small danger autoFocus disabled={busy} onClick={() => act(() =>
                            api(`/api/plugins/${encodeURIComponent(id)}${deleteData ? '?data=true' : ''}`, {method: 'DELETE'}))}>
                            Delete
                        </Button>
                        <Button small onClick={() => setDeleting(false)}>Cancel</Button>
                    </span>
                </div>
                : <Button small danger disabled={busy} onClick={() => {
                    setDeleteData(false);
                    setDeleting(true);
                }}>Delete</Button>)}
            {plugin.problem && <ErrorText>Can't start: {plugin.problem}</ErrorText>}
            {error && <ErrorText>{error}</ErrorText>}
        </div>
    </div>;
}

/**
 * @return what's going on with the plugin, and what happens to it when Kijkbuis restarts
 */
function status(plugin: PluginDetails, safeMode: boolean): string {
    if (plugin.removed) {
        return 'Deleted, stops on restart';
    }
    if (plugin.running) {
        return plugin.on ? 'Running' : 'Running, stops on restart';
    }
    if (!plugin.on || plugin.problem) {
        return 'Off';
    }
    return safeMode ? 'Off in safe mode' : 'Starts on restart';
}

/**
 * A switch for whether a plugin starts with Kijkbuis.
 */
function Switch({on, label, disabled, onChange}: { on: boolean, label: string, disabled: boolean, onChange: (on: boolean) => void }) {
    return <button
        type="button"
        role="switch"
        aria-checked={on}
        aria-label={label}
        title={label}
        disabled={disabled}
        onClick={() => onChange(!on)}
        className="flex items-center gap-2 font-mono text-xs uppercase tracking-[0.15em] focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-accent disabled:opacity-50"
    >
        <span className={`flex h-5 w-9 items-center border transition-colors ${on ? 'border-accent bg-accent' : 'border-fg/70'}`}>
            <span className={`size-3 transition-transform ${on ? 'translate-x-5 bg-screen' : 'translate-x-1 bg-fg'}`}/>
        </span>
        {on ? 'On' : 'Off'}
    </button>;
}

/**
 * Uploads a plugin's jar. It's off until an admin turns it on, and starts when Kijkbuis restarts.
 */
function UploadForm() {
    const router = useRouter();
    const input = useRef<HTMLInputElement>(null);
    const [file, setFile] = useState<File | null>(null);
    const [busy, setBusy] = useState(false);
    const [error, setError] = useState<string | null>(null);
    const [uploaded, setUploaded] = useState<string | null>(null);

    async function upload() {
        if (!file) {
            return;
        }
        setBusy(true);
        setError(null);
        setUploaded(null);
        try {
            const plugin = await api<PluginDetails>('/api/plugins', {method: 'POST', body: file, headers: {'Content-Type': 'application/java-archive'}});
            setUploaded(`Added ${plugin.name}. Turn it on above, and restart Kijkbuis to start it.`);
            setFile(null);
            if (input.current) {
                input.current.value = '';
            }
            await router.invalidate();
        } catch (uploadError) {
            setError(errorMessage(uploadError));
        } finally {
            setBusy(false);
        }
    }

    return <div className="grid justify-items-start gap-3">
        <p className="text-sm text-muted">
            A plugin can do anything Kijkbuis can, so only add plugins you trust. Uploading a plugin that's here already
            replaces it.
        </p>
        <div className="flex flex-wrap items-center gap-3">
            <input ref={input} type="file" accept=".jar,application/java-archive" aria-label="Plugin jar"
                   onChange={(event: ChangeEvent<HTMLInputElement>) => setFile(event.target.files?.[0] ?? null)}
                   className="text-sm file:mr-3 file:border file:border-fg/70 file:bg-transparent file:px-3 file:py-1.5 file:font-mono file:text-xs file:uppercase file:text-fg"/>
            <Button small disabled={!file || busy} onClick={upload}>{busy ? 'Uploading…' : 'Upload'}</Button>
        </div>
        {uploaded && <p role="status" className="text-sm">{uploaded}</p>}
        {error && <ErrorText>{error}</ErrorText>}
    </div>;
}
