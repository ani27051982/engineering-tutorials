/**
 * Dashboard route page that sets the title metadata and re-exports the
 * DashboardPage Server Component.
 *
 * @author Animesh Kumar Dubey
 */
import type { Metadata } from 'next';
import { DashboardPage } from '@/dashboard/DashboardPage';

export const metadata: Metadata = { title: 'Dashboard' };

export default DashboardPage;
