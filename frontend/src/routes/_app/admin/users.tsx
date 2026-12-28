import {createFileRoute} from '@tanstack/react-router';
import {useCallback} from 'react';
import {api} from '#/lib/api';
import {useAction} from '#/lib/admin';
import {formatAgo, useNow} from '#/lib/time';
import type {ApiKey, UserDetails} from '#/lib/types';
import {ApiKeyRow} from '#/components/ApiKeys';
import {AdminSection, ConfirmButton, ErrorText} from '#/components/admin/AdminParts';
import {PRIVILEGE_NAMES, Tags} from '#/components/Tags';

export const Route = createFileRoute('/_app/admin/users')({
    loader: async () => {
        const [users, apiKeys] = await Promise.all([
            api<UserDetails[]>('/api/users'),
            api<(ApiKey & { userId: string })[]>('/api/api-keys'),
        ]);
        return {users, apiKeys};
    },
    component: UsersPage,
});

/**
 * Everyone who has logged in. Accounts come from the identity provider, so there's nothing to create or edit here.
 */
function UsersPage() {
    const {users, apiKeys} = Route.useLoaderData();
    const {user: me} = Route.useRouteContext();
    const now = useNow();

    return <div className="grid gap-12">
        <AdminSection title={`Users · ${users.length}`}>
            <ul className="divide-y divide-line border-y border-line">
                {users.map((user) => <li key={user.id}><UserRow user={user} isMe={user.id === me.id} now={now}/></li>)}
            </ul>
        </AdminSection>

        {apiKeys.length > 0 && <AdminSection title={`API keys · ${apiKeys.length}`}>
            <ul className="divide-y divide-line border-y border-line">
                {apiKeys.map((key) => <li key={key.id}>
                    <ApiKeyRow apiKey={key} now={now} path="/api/api-keys"
                               owner={users.find((user) => user.id === key.userId)?.displayName}/>
                </li>)}
            </ul>
        </AdminSection>}
    </div>;
}

function UserRow({user, isMe, now}: { user: UserDetails, isMe: boolean, now: number }) {
    const signOutUser = useCallback(() => api(`/api/users/${user.id}/sessions`, {method: 'DELETE'}), [user.id]);
    const signOut = useAction(signOutUser);

    return <div className="grid gap-3 py-4 lg:grid-cols-[minmax(0,1fr)_minmax(0,1fr)_auto] lg:items-center lg:gap-6">
        <div className="grid min-w-0 gap-0.5">
            <p className="truncate">
                {user.displayName}
                {isMe && <span className="ml-2 font-mono text-xs uppercase tracking-[0.15em] text-accent">You</span>}
            </p>
            <p className="truncate text-sm text-muted">
                {user.username} · seen {formatAgo(user.lastSeenAt, now)}
                {user.sessionCount > 0 ? ` · on ${user.sessionCount} ${user.sessionCount === 1 ? 'browser' : 'browsers'}` : ' · signed out'}
                {user.apiKeyCount > 0 && ` · ${user.apiKeyCount} API ${user.apiKeyCount === 1 ? 'key' : 'keys'}`}
            </p>
        </div>
        <div className="grid gap-2 text-sm">
            <Tags values={user.privileges.map((privilege) => PRIVILEGE_NAMES[privilege] ?? privilege)}
                  empty="Can watch"/>
            {user.groups.length > 0 &&
                <p className="truncate text-muted" title={user.groups.join(', ')}>Groups: {user.groups.join(', ')}</p>}
        </div>
        <div className="grid justify-items-start gap-2 lg:justify-items-end">
            <ConfirmButton
                label="Sign out"
                confirmLabel={user.apiKeyCount > 0 ? 'Sign out, revoke keys' : isMe ? 'Sign me out everywhere' : 'Sign out everywhere'}
                disabled={signOut.pending || (user.sessionCount === 0 && user.apiKeyCount === 0 && !isMe)}
                onConfirm={() => signOut.run()}
            />
            {signOut.error && <ErrorText>{signOut.error}</ErrorText>}
        </div>
    </div>;
}
