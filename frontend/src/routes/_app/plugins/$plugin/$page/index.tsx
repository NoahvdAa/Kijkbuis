import {createFileRoute} from '@tanstack/react-router';
import {loadViewerPage, PluginPageError, PluginPageView, validateFilters} from '#/components/PluginPage';

export const Route = createFileRoute('/_app/plugins/$plugin/$page/')({
    validateSearch: validateFilters,
    loaderDeps: ({search}) => ({search}),
    loader: ({params, deps}) => loadViewerPage(params.plugin, params.page, null, deps.search),
    component: Page,
    errorComponent: PluginPageError,
});

function Page() {
    const navigate = Route.useNavigate();
    return <PluginPageView page={Route.useLoaderData()} onFilter={(search) => navigate({search})}/>;
}
