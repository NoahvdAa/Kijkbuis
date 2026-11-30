import {createFileRoute} from '@tanstack/react-router';
import {loadViewerPage, PluginPageError, PluginPageView, validateFilters} from '#/components/PluginPage';

export const Route = createFileRoute('/_app/plugins/$plugin/$page/$subPage')({
    validateSearch: validateFilters,
    loaderDeps: ({search}) => ({search}),
    loader: ({params, deps}) => loadViewerPage(params.plugin, params.page, params.subPage, deps.search),
    component: SubPage,
    errorComponent: PluginPageError,
});

function SubPage() {
    const navigate = Route.useNavigate();
    return <PluginPageView page={Route.useLoaderData()} onFilter={(search) => navigate({search})}/>;
}
