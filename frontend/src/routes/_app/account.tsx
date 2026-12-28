import {createFileRoute, useNavigate} from '@tanstack/react-router';
import {useCallback, useState} from 'react';
import {api, errorMessage} from '#/lib/api';
import {useAction} from '#/lib/admin';
import {logout} from '#/lib/auth';
import {loadPluginSections} from '#/lib/plugins';
import {formatAgo, useNow} from '#/lib/time';
import type {ApiKey, Session} from '#/lib/types';
import {OwnApiKeys} from '#/components/ApiKeys';
import {MenuScreen} from '#/components/MenuScreen';
import {Button} from '#/components/Button';
import {PluginSections} from '#/components/PluginSections';
import {PRIVILEGE_NAMES, Tags} from '#/components/Tags';
import {AdminSection, ConfirmButton, ErrorText} from '#/components/admin/AdminParts';

export const Route = createFileRoute('/_app/account')({
    loader: async () => {
        const [sections, sessions, apiKeys] = await Promise.all([
            loadPluginSections('account'),
            api<Session[]>('/api/me/sessions'),
            api<ApiKey[]>('/api/me/api-keys'),
        ]);
        return {sections, sessions, apiKeys};
    },
    component: AccountPage,
});

function AccountPage() {
    const {user} = Route.useRouteContext();
    const {sections, sessions, apiKeys} = Route.useLoaderData();
    const navigate = useNavigate();
    const [loggingOut, setLoggingOut] = useState(false);
    const [error, setError] = useState<string | null>(null);

    async function logOut() {
        setLoggingOut(true);
        setError(null);
        try {
            await logout();
            await navigate({to: '/login'});
        } catch (e) {
            setError(errorMessage(e));
            setLoggingOut(false);
        }
    }

    return <MenuScreen title="Account">
        <dl className="grid gap-x-10 gap-y-5 sm:grid-cols-[max-content_1fr]">
            <Detail label="Name">{user.displayName}</Detail>
            <Detail label="Username">{user.username}</Detail>
            <Detail label="Privileges">
                <Tags values={user.privileges.map((privilege) => PRIVILEGE_NAMES[privilege] ?? privilege)}/>
            </Detail>
            <Detail label="Groups">
                <Tags values={user.groups}/>
            </Detail>
        </dl>

        {sections.length > 0 && <div className="mt-12 grid gap-12">
            <PluginSections sections={sections}/>
        </div>}

        <div className="mt-12">
            <Sessions sessions={sessions}/>
        </div>

        <div className="mt-12">
            <OwnApiKeys keys={apiKeys}/>
        </div>

        <div className="mt-12 grid justify-items-start gap-3">
            <Button onClick={logOut} disabled={loggingOut}>{loggingOut ? 'Logging out…' : 'Log out'}</Button>
            {error && <p role="alert" className="text-teletext-red">{error}</p>}
        </div>
    </MenuScreen>;
}

function Detail({label, children}: { label: string, children: React.ReactNode }) {
    return <>
        <dt className="font-mono text-xs uppercase tracking-[0.2em] text-muted sm:pt-1">{label}</dt>
        <dd className="-mt-3 sm:mt-0">{children}</dd>
    </>;
}

const signOutOtherSessions = () => api('/api/me/sessions', {method: 'DELETE'});

/**
 * The browsers the user is logged in on, so they can sign out on ones they lost or no longer use.
 */
function Sessions({sessions}: { sessions: Session[] }) {
    const now = useNow();
    const signOutOthers = useAction(signOutOtherSessions);
    // The browser asking is nearly always the most recently used one anyway
    const sorted = [...sessions].sort((a, b) => Number(b.current) - Number(a.current));
    const others = sessions.filter((session) => !session.current).length;

    return <AdminSection
        title={`Logged in on · ${sessions.length}`}
        actions={others > 0 && <ConfirmButton
            label="Sign out others"
            confirmLabel={others === 1 ? 'Sign out the other browser' : `Sign out ${others} other browsers`}
            disabled={signOutOthers.pending}
            onConfirm={() => signOutOthers.run()}
        />}
    >
        {signOutOthers.error && <ErrorText>{signOutOthers.error}</ErrorText>}
        <ul className="divide-y divide-line border-y border-line">
            {sorted.map((session) => <li key={session.id}><SessionRow session={session} now={now}/></li>)}
        </ul>
    </AdminSection>;
}

function SessionRow({session, now}: { session: Session, now: number }) {
    const signOutSession = useCallback(() => api(`/api/me/sessions/${encodeURIComponent(session.id)}`, {method: 'DELETE'}), [session.id]);
    const signOut = useAction(signOutSession);

    return <div className="grid gap-3 py-4 sm:grid-cols-[minmax(0,1fr)_auto] sm:items-center sm:gap-6">
        <div className="grid min-w-0 gap-0.5">
            <p className="truncate">
                {deviceName(session)}
                {session.current &&
                    <span className="ml-2 font-mono text-xs uppercase tracking-[0.15em] text-accent">This browser</span>}
            </p>
            <p className="truncate text-sm text-muted">
                Used {formatAgo(session.lastSeenAt, now)} · logged in {formatAgo(session.createdAt, now)}
            </p>
        </div>
        {!session.current && <div className="grid justify-items-start gap-2 sm:justify-items-end">
            <ConfirmButton
                label="Sign out"
                confirmLabel="Sign out there"
                disabled={signOut.pending}
                onConfirm={() => signOut.run()}
            />
            {signOut.error && <ErrorText>{signOut.error}</ErrorText>}
        </div>}
    </div>;
}

/**
 * @return what the session was started on, such as "Firefox on macOS"
 */
function deviceName({browser, os}: Session): string {
    if (os) {
        return `${browser ?? 'Browser'} on ${os}`;
    }
    return browser ?? 'Unknown browser';
}
