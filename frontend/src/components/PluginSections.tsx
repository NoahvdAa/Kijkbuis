import {useNavigate} from '@tanstack/react-router';
import {useCallback, useEffect, useRef, useState} from 'react';
import {formatDateTime} from '#/lib/time';
import {useTv} from '#/lib/tv';
import type {PluginComponent, PluginListItem, PluginListLayout, PluginSection, PluginTableCell} from '#/lib/types';
import {AdminSection} from './admin/AdminParts';
import {Button} from './Button';
import {EpgImage} from './EpgImage';
import {ArrowLeftIcon, ArrowRightIcon} from './Icons';
import {SectionFilter} from './SectionFilter';
import {SectionForm} from './SectionForm';

type OnFilter = (search: Record<string, string | number | boolean>) => void;

/**
 * The sections plugins add to a page. Plugins only say what to show, so it's drawn here to fit in with the rest of
 * Kijkbuis.
 *
 * @param onFilter opens the page again with what's filled in in a filter, on a plugin's own page
 */
export function PluginSections({sections, onFilter}: { sections: PluginSection[], onFilter?: OnFilter }) {
    return sections.map((section, index) => <AdminSection key={`${section.plugin}-${index}`} title={section.title}>
        {section.components.map((component, componentIndex) => <Component key={componentIndex} component={component}
                                                                          onFilter={onFilter}/>)}
    </AdminSection>);
}

function Component({component, onFilter}: { component: PluginComponent, onFilter?: OnFilter }) {
    switch (component.type) {
        case 'text':
            return <p className="whitespace-pre-line">{component.text}</p>;
        case 'stats':
            return <Stats stats={component.stats}/>;
        case 'list':
            return <ItemList items={component.items} emptyText={component.emptyText} layout={component.layout}/>;
        case 'table':
            return <Table columns={component.columns} rows={component.rows} emptyText={component.emptyText}/>;
        case 'form':
            return <SectionForm form={component}/>;
        case 'filter':
            // Starts over with what the plugin says is filled in, each time the page opens with other filters
            return onFilter ?
                <SectionFilter key={JSON.stringify(component.inputs.map((input) => input.value))} filter={component}
                               onApply={onFilter}/> : null;
        default:
            // A kind of component this frontend doesn't know
            return null;
    }
}

function Stats({stats}: { stats: { label: string, value: string }[] }) {
    return <dl className="grid grid-cols-[repeat(auto-fill,minmax(10rem,1fr))] gap-3">
        {stats.map((stat, index) => <div key={index} className="border border-line p-4">
            <dt className="font-mono text-xs uppercase tracking-[0.2em] text-muted">{stat.label}</dt>
            <dd className="mt-2 font-mono text-2xl tabular-nums">{stat.value}</dd>
        </div>)}
    </dl>;
}

function ItemList({items, emptyText, layout}: {
    items: PluginListItem[],
    emptyText: string | null,
    layout: PluginListLayout
}) {
    if (items.length === 0) {
        return <p className="text-muted">{emptyText ?? 'Nothing here yet.'}</p>;
    }
    return layout === 'carousel' ? <Carousel items={items}/> : <Rows items={items}/>;
}

function Rows({items}: { items: PluginListItem[] }) {
    // Items without an image keep an empty space for it, so the titles line up
    const hasImages = items.some((item) => item.imageUrl);
    return <ul className="divide-y divide-line border-y border-line">
        {items.map((item, index) => <li key={index} className="flex items-center gap-4 py-3 sm:px-2">
            {hasImages && <div className="aspect-video w-24 shrink-0 bg-raised sm:w-32">
                {item.imageUrl && <EpgImage src={item.imageUrl} lazy className="size-full object-cover"/>}
            </div>}
            <div className="grid min-w-0 flex-1 gap-1">
                <p className="truncate">{item.title}</p>
                {item.subtitle && <p className="truncate text-sm text-muted">{item.subtitle}</p>}
                {item.description && <p className="line-clamp-2 text-sm text-muted">{item.description}</p>}
            </div>
            {(item.detail || item.time) &&
                <div className="grid shrink-0 justify-items-end gap-1 font-mono text-sm text-muted tabular-nums">
                    {item.detail && <span>{item.detail}</span>}
                    {item.time && <time dateTime={item.time}>{formatDateTime(item.time)}</time>}
                </div>}
            {item.watch && <WatchButton channelId={item.watch} label={`Watch ${item.title}`}/>}
        </li>)}
    </ul>;
}

const scrollButtonClassName = 'absolute grid size-10 -translate-y-1/2 place-items-center border border-fg/70 bg-screen text-fg '
    + 'transition-colors hover:bg-fg hover:text-screen focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-accent';

/**
 * Items side by side as cards, which scroll sideways. The arrows scroll a screen of cards at a time, and only show
 * while there's more that way.
 */
function Carousel({items}: { items: PluginListItem[] }) {
    const scroller = useRef<HTMLUListElement>(null);
    const [canScrollBack, setCanScrollBack] = useState(false);
    const [canScrollOn, setCanScrollOn] = useState(false);

    const update = useCallback(() => {
        const element = scroller.current;
        if (element) {
            // Scroll positions can be fractions of a pixel, so the ends are a pixel wide
            setCanScrollBack(element.scrollLeft > 1);
            setCanScrollOn(element.scrollLeft + element.clientWidth < element.scrollWidth - 1);
        }
    }, []);

    useEffect(() => {
        update();
        const observer = new ResizeObserver(update);
        observer.observe(scroller.current!);
        return () => observer.disconnect();
    }, [update, items]);

    function scroll(direction: -1 | 1) {
        const element = scroller.current!;
        const card = element.firstElementChild as HTMLElement;
        const gap = parseFloat(getComputedStyle(element).columnGap) || 0;
        // As many whole cards as fit, so the one cut off at the edge comes into view first
        const step = card.offsetWidth + gap;
        const cards = Math.max(1, Math.floor((element.clientWidth + gap) / step));
        const smooth = !matchMedia('(prefers-reduced-motion: reduce)').matches;
        element.scrollBy({left: direction * cards * step, behavior: smooth ? 'smooth' : 'auto'});
    }

    // Items without an image keep an empty space for it, so the titles line up
    const hasImages = items.some((item) => item.imageUrl);
    // Next to the images, or halfway down the cards without them
    const buttonTop = hasImages ? 'top-[calc(var(--card)*9/32)]' : 'top-1/2';
    // Without min-w-0, the section's grid would grow to fit every card, rather than letting them scroll
    return <div className="relative min-w-0 [--card:15rem] sm:[--card:16rem]">
        <ul ref={scroller} onScroll={update}
            className="flex snap-x snap-mandatory gap-3 overflow-x-auto overscroll-x-contain [scrollbar-width:thin]">
            {items.map((item, index) => <li key={index}
                                            className="flex w-(--card) shrink-0 snap-start flex-col border border-line">
                {hasImages && <div className="aspect-video bg-raised">
                    {item.imageUrl && <EpgImage src={item.imageUrl} lazy className="size-full object-cover"/>}
                </div>}
                <div className="flex flex-1 flex-col gap-1 p-3">
                    <p className="line-clamp-2">{item.title}</p>
                    {item.subtitle && <p className="truncate text-sm text-muted">{item.subtitle}</p>}
                    {item.description && <p className="mt-1 line-clamp-3 text-sm text-muted">{item.description}</p>}
                    {(item.detail || item.time || item.watch) &&
                        <div className="mt-auto flex items-end justify-between gap-3 pt-3">
                            <div className="grid gap-1 font-mono text-xs text-muted tabular-nums">
                                {item.detail && <span>{item.detail}</span>}
                                {item.time && <time dateTime={item.time}>{formatDateTime(item.time)}</time>}
                            </div>
                            {item.watch && <WatchButton channelId={item.watch} label={`Watch ${item.title}`}/>}
                        </div>}
                </div>
            </li>)}
        </ul>
        {canScrollBack && <button type="button" aria-label="Scroll left" onClick={() => scroll(-1)}
                                  className={`${scrollButtonClassName} ${buttonTop} left-2`}>
            <ArrowLeftIcon/>
        </button>}
        {canScrollOn && <button type="button" aria-label="Scroll right" onClick={() => scroll(1)}
                                className={`${scrollButtonClassName} ${buttonTop} right-2`}>
            <ArrowRightIcon/>
        </button>}
    </div>;
}

function Table({columns, rows, emptyText}: { columns: string[], rows: PluginTableCell[][], emptyText: string | null }) {
    if (rows.length === 0) {
        return <p className="text-muted">{emptyText ?? 'Nothing here yet.'}</p>;
    }

    // Columns of numbers line up on the right, heading included. Empty cells don't count either way.
    const numeric = columns.map((_, column) => rows.some((row) => typeof row[column] === 'number')
        && rows.every((row) => row[column] === null || typeof row[column] === 'number'));
    // Scrolls by itself on narrow screens, rather than making the page wider
    return <div className="overflow-x-auto">
        <table className="w-full border-y border-line text-sm">
            <thead>
            <tr className="border-b border-line">
                {columns.map((column, index) => <th
                    key={index}
                    scope="col"
                    className={`px-3 py-2.5 font-mono text-xs font-normal uppercase tracking-[0.2em] whitespace-nowrap text-muted ${numeric[index] ? 'text-right' : 'text-left'}`}
                >
                    {column}
                </th>)}
            </tr>
            </thead>
            <tbody className="divide-y divide-line">
            {rows.map((row, rowIndex) => <tr key={rowIndex}>
                {row.map((cell, index) => <td key={index}
                                              className={`px-3 py-2.5 ${numeric[index] ? 'text-right' : ''}`}>
                    <TableCell cell={cell}/>
                </td>)}
            </tr>)}
            </tbody>
        </table>
    </div>;
}

function TableCell({cell}: { cell: PluginTableCell }) {
    if (cell === null) {
        return null;
    }
    if (typeof cell === 'number') {
        return <span className="font-mono tabular-nums">{cell.toLocaleString()}</span>;
    }
    if (typeof cell === 'object') {
        return 'watch' in cell
            ? <WatchButton channelId={cell.watch}/>
            : <time dateTime={cell.time} className="font-mono whitespace-nowrap tabular-nums">{formatDateTime(cell.time)}</time>;
    }
    return cell;
}

/**
 * Puts a channel on the TV, on the screen picked in multiview, and goes back to the TV, like picking it from the
 * channels.
 *
 * @param label what screen readers say, when the button's own text doesn't say what it watches
 */
function WatchButton({channelId, label}: { channelId: string, label?: string }) {
    const {watch} = useTv();
    const navigate = useNavigate();

    return <Button small aria-label={label} className="shrink-0" onClick={() => {
        watch(channelId);
        navigate({to: '/'});
    }}>Watch</Button>;
}
