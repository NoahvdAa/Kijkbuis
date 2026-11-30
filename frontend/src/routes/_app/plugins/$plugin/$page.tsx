import {createFileRoute, getRouteApi, Link, Outlet} from '@tanstack/react-router';
import {MenuScreen} from '#/components/MenuScreen';

const appRoute = getRouteApi('/_app');

/**
 * A page a plugin adds next to the channels and the guide, with a tab for each of its sub-pages.
 */
export const Route = createFileRoute('/_app/plugins/$plugin/$page')({
    component: ViewerPageLayout,
});

const tabClassName = 'border-b-2 border-transparent pb-2 font-mono text-xs uppercase tracking-[0.2em] whitespace-nowrap text-muted hover:text-fg '
    + 'focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-accent';

function ViewerPageLayout() {
    const {plugin, page} = Route.useParams();
    const link = appRoute.useLoaderData().find((item) => item.plugin === plugin && item.id === page);

    if (!link) {
        return <MenuScreen title="Not found">
            <p className="text-muted">This page isn't there, or you can't see it.</p>
        </MenuScreen>;
    }

    const activeProps = {className: 'border-accent! text-fg!'};
    return <MenuScreen title={link.title}>
        <div className="grid gap-8">
            {link.subPages.length > 0 &&
                <nav aria-label={link.title} className="-mb-px flex gap-6 overflow-x-auto border-b border-line">
                    {/* Exact, so it isn't active on its sub-pages, but whatever is filled in in the filters doesn't matter */}
                    <Link to="/plugins/$plugin/$page" params={{plugin, page}} activeOptions={{exact: true, includeSearch: false}}
                          className={tabClassName} activeProps={activeProps}>
                        {link.title}
                    </Link>
                    {link.subPages.map((subPage) => <Link
                        key={subPage.id}
                        to="/plugins/$plugin/$page/$subPage"
                        params={{plugin, page, subPage: subPage.id}}
                        activeOptions={{includeSearch: false}}
                        className={tabClassName}
                        activeProps={activeProps}
                    >
                        {subPage.title}
                    </Link>)}
                </nav>}
            <Outlet/>
        </div>
    </MenuScreen>;
}
