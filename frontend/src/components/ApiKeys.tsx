import {type FormEvent, type ReactNode, useCallback, useState} from 'react';
import {useRouter} from '@tanstack/react-router';
import {useAction} from '#/lib/admin';
import {api, errorMessage} from '#/lib/api';
import {formatAgo, formatDate, HOUR, useNow} from '#/lib/time';
import type {ApiKey} from '#/lib/types';
import {AdminSection, ConfirmButton, ErrorText} from './admin/AdminParts';
import {Button} from './Button';
import {Field, fieldClassName} from './Field';

const DAY = 24 * HOUR;

/** How long a new key can work for, in days */
const LIFETIMES: [number | null, string][] = [
    [null, 'Never'],
    [30, 'In 30 days'],
    [90, 'In 90 days'],
    [365, 'In a year'],
];

/**
 * The user's own API keys, which let scripts use Kijkbuis as them.
 */
export function OwnApiKeys({keys}: { keys: ApiKey[] }) {
    const now = useNow();
    const [creating, setCreating] = useState(false);
    const [token, setToken] = useState<string | null>(null);

    return <AdminSection
        title={`API keys · ${keys.length}`}
        actions={!creating && <Button small onClick={() => {
            setToken(null);
            setCreating(true);
        }}>New key</Button>}
    >
        {creating && <NewApiKeyForm
            onCreated={(created) => {
                setToken(created);
                setCreating(false);
            }}
            onCancel={() => setCreating(false)}
        />}
        {token && <NewToken token={token} onDone={() => setToken(null)}/>}
        {keys.length > 0
            ? <ul className="divide-y divide-line border-y border-line">
                {keys.map((key) => <li key={key.id}><ApiKeyRow apiKey={key} now={now} path="/api/me/api-keys"/></li>)}
            </ul>
            : !creating && <p className="text-muted">
                Keys let scripts use Kijkbuis as you, without logging in.
            </p>}
    </AdminSection>;
}

/**
 * @param path  where the key is revoked, which is somewhere else for admins revoking anyone's
 * @param owner whose key it is, if that's not obvious
 */
export function ApiKeyRow({apiKey, now, path, owner}: { apiKey: ApiKey, now: number, path: string, owner?: ReactNode }) {
    const revokeKey = useCallback(() => api(`${path}/${apiKey.id}`, {method: 'DELETE'}), [path, apiKey.id]);
    const revoke = useAction(revokeKey);
    const expired = apiKey.expiresAt !== null && Date.parse(apiKey.expiresAt) <= now;

    return <div className="grid gap-3 py-4 sm:grid-cols-[minmax(0,1fr)_auto] sm:items-center sm:gap-6">
        <div className="grid min-w-0 gap-0.5">
            <p className="truncate">
                {apiKey.name}
                {owner && <span className="text-muted"> · {owner}</span>}
                {expired &&
                    <span className="ml-2 font-mono text-xs uppercase tracking-[0.15em] text-teletext-red">Expired</span>}
            </p>
            <p className="text-sm text-muted">
                {[
                    apiKey.lastUsedAt ? `Used ${formatAgo(apiKey.lastUsedAt, now)}` : 'Never used',
                    `made ${formatAgo(apiKey.createdAt, now)}`,
                    apiKey.expiresAt && `${expired ? 'expired' : 'expires'} ${formatDate(apiKey.expiresAt)}`,
                ].filter(Boolean).join(' · ')}
            </p>
        </div>
        <div className="grid justify-items-start gap-2 sm:justify-items-end">
            <ConfirmButton
                label="Revoke"
                confirmLabel="Revoke this key"
                disabled={revoke.pending}
                onConfirm={() => revoke.run()}
            />
            {revoke.error && <ErrorText>{revoke.error}</ErrorText>}
        </div>
    </div>;
}

function NewApiKeyForm({onCreated, onCancel}: { onCreated: (token: string) => void, onCancel: () => void }) {
    const router = useRouter();
    const [name, setName] = useState('');
    const [days, setDays] = useState<number | null>(null);
    const [saving, setSaving] = useState(false);
    const [error, setError] = useState<string | null>(null);

    async function create(event: FormEvent) {
        event.preventDefault();
        setSaving(true);
        setError(null);
        try {
            const created = await api<ApiKey & { token: string }>('/api/me/api-keys', {
                method: 'POST',
                json: {
                    name: name.trim(),
                    expiresAt: days !== null ? new Date(Date.now() + days * DAY).toISOString() : null,
                },
            });
            onCreated(created.token);
            await router.invalidate();
        } catch (e) {
            setError(errorMessage(e));
            setSaving(false);
        }
    }

    return <form onSubmit={create} className="grid gap-5 sm:grid-cols-2">
        <Field label="Name" hint="What it's for, to tell your keys apart.">
            <input required autoFocus value={name} onChange={(event) => setName(event.target.value)} maxLength={100}
                   placeholder="Nightly refresh" className={fieldClassName}/>
        </Field>
        <Field label="Expires">
            <select value={days ?? ''} onChange={(event) => setDays(event.target.value ? Number(event.target.value) : null)}
                    className={fieldClassName}>
                {LIFETIMES.map(([lifetime, label]) => <option key={label} value={lifetime ?? ''}>{label}</option>)}
            </select>
        </Field>
        <p className="text-sm text-muted sm:col-span-2">
            Anyone with this key can do everything you can, so keep it as safe as a password.
        </p>
        <div className="flex flex-wrap items-center gap-3 sm:col-span-2">
            <Button small type="submit" disabled={saving}>{saving ? 'Making key…' : 'Make key'}</Button>
            <Button small onClick={onCancel} disabled={saving}>Cancel</Button>
            {error && <ErrorText>{error}</ErrorText>}
        </div>
    </form>;
}

/**
 * Shows a new key, which can't be looked up again later.
 */
function NewToken({token, onDone}: { token: string, onDone: () => void }) {
    const [copied, setCopied] = useState(false);

    return <div className="grid gap-3 border border-accent/60 p-4">
        <Field label="Your new key" hint="Copy it now, since Kijkbuis won't show it again.">
            <input readOnly value={token} onFocus={(event) => event.target.select()} spellCheck={false}
                   className={`${fieldClassName} min-w-0 font-mono text-sm`}/>
        </Field>
        <div className="flex flex-wrap gap-3">
            {/* Browsers only let pages copy over HTTPS. Without it, selecting the key above still works. */}
            {window.isSecureContext && <Button small onClick={() => navigator.clipboard.writeText(token)
                .then(() => setCopied(true), () => setCopied(false))}>{copied ? 'Copied' : 'Copy'}</Button>}
            <Button small onClick={onDone}>Done</Button>
        </div>
    </div>;
}
